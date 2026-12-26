use super::Anim;
use crate::ext::{source_of_image, ScaleType};
use anyhow::Result;
use macroquad::prelude::*;
use miniquad::{Texture, TextureFormat, TextureParams, TextureWrap, UniformType};
use serde::Deserialize;
use std::io::Write;
use tempfile::NamedTempFile;

/// 视频解码后端。
///
/// 桌面端由 `prpr-avc`（libavformat / libavcodec）实现，Android 端由 `video_android`
/// （MediaCodec）实现。引擎只关心「第几秒该出哪一帧」，不关心下面用什么解。
pub trait VideoSource: Send {
    /// 视频总时长（秒）。
    fn duration(&self) -> f64;

    /// 画面尺寸。YUV420 下 U/V 是宽高各一半。
    fn size(&self) -> (u32, u32);

    /// 把「已经播了 `elapsed` 秒」换算成解码器自己的时间戳单位。
    fn timestamp_of(&self, elapsed: f64) -> i64;

    /// 色彩元数据：`(matrix, full_range)`，matrix 为 0=BT.601 / 1=BT.709 / 2=BT.2020。
    /// 可在播放中随输出格式变化，渲染侧据此切换 shader 矩阵。
    fn color(&self) -> (u8, bool) {
        (0, false)
    }

    /// 解出 `ts_us` 附近的帧，把 Y / U / V 三个**紧凑**平面交给回调（附带该帧 pts）。
    fn frame_at(&mut self, ts_us: i64, cb: &mut dyn FnMut(&[u8], &[u8], &[u8], i64));
}

#[cfg(target_os = "android")]
fn open_video(path: &str) -> Result<Box<dyn VideoSource>> {
    Ok(Box::new(super::video_android::AndroidVideo::open(path)?))
}

#[cfg(not(target_os = "android"))]
fn open_video(path: &str) -> Result<Box<dyn VideoSource>> {
    let video = prpr_avc::Video::open(path, prpr_avc::AVPixelFormat::YUV420P)?;
    Ok(Box::new(video))
}

#[cfg(not(target_os = "android"))]
impl VideoSource for prpr_avc::Video {
    fn duration(&self) -> f64 {
        prpr_avc::Video::duration(self)
    }

    fn size(&self) -> (u32, u32) {
        let f = self.stream_format();
        (f.width as u32, f.height as u32)
    }

    fn timestamp_of(&self, elapsed: f64) -> i64 {
        self.elapsed_to_timestamp(elapsed)
    }

    fn frame_at(&mut self, ts_us: i64, cb: &mut dyn FnMut(&[u8], &[u8], &[u8], i64)) {
        self.seek(ts_us);
        self.with_frame(|frame, pts| {
            // libav 的每行长度带对齐填充，`get_data` 会按行裁成紧凑数据。
            let mut y = Vec::new();
            let mut u = Vec::new();
            let mut v = Vec::new();
            frame.get_data(0, &mut y);
            frame.get_data_half(1, &mut u);
            frame.get_data_half(2, &mut v);
            cb(&y, &u, &v, pts);
        });
    }
}

fn f32_one() -> f32 {
    1.
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VideoAttach {
    pub line: usize,
    #[serde(default = "f32_one")]
    pub position_x_factor: f32,
    #[serde(default = "f32_one")]
    pub position_y_factor: f32,
    #[serde(default = "f32_one")]
    pub rotation_factor: f32,
    #[serde(default = "f32_one")]
    pub alpha_factor: f32,
    #[serde(default = "f32_one")]
    pub tint_factor: f32,
    #[serde(default)]
    pub scale_x_mode: u8,
    #[serde(default)]
    pub scale_y_mode: u8,
}

pub struct Video {
    video: Box<dyn VideoSource>,
    pub video_file: NamedTempFile,

    material: Material,
    tex_y: Texture2D,
    tex_u: Texture2D,
    tex_v: Texture2D,

    tex_width: u32,
    tex_height: u32,
    color: (u8, bool),

    start_time: f64,
    pub duration: f64,
    last_pts: i64,
    scale_type: ScaleType,
    alpha: Anim<f32>,
    dim: Anim<f32>,
}

fn new_tex(w: u32, h: u32) -> Texture2D {
    Texture2D::from_miniquad_texture(Texture::new_render_texture(
        unsafe { get_internal_gl() }.quad_context,
        TextureParams {
            width: w.max(2),
            height: h.max(2),
            format: TextureFormat::Alpha,
            filter: FilterMode::Linear,
            wrap: TextureWrap::Clamp,
        },
    ))
}

/// 按色彩标准与范围设置 YUV→RGB 矩阵（R21）。
fn apply_color(material: &mut Material, (matrix, full_range): (u8, bool)) {
    let (kr, kb) = match matrix {
        1 => (0.2126_f32, 0.0722_f32), // BT.709
        2 => (0.2627_f32, 0.0593_f32), // BT.2020
        _ => (0.299_f32, 0.114_f32),   // BT.601
    };
    let kg = 1. - kr - kb;
    let (y_scale, y_offset) = if full_range {
        (1.0_f32, 0.0_f32)
    } else {
        (1.1643_f32, -1.1643_f32 * 0.0625_f32)
    };
    material.set_uniform("u_r_coeff", vec3(1., 0., 2. * (1. - kr)));
    material.set_uniform("u_g_coeff", vec3(1., -2. * kb * (1. - kb) / kg, -2. * kr * (1. - kr) / kg));
    material.set_uniform("u_b_coeff", vec3(1., 2. * (1. - kb), 0.));
    material.set_uniform("u_y_range", vec2(y_scale, y_offset));
}

impl Video {
    pub fn new(data: Vec<u8>, start_time: f64, scale_type: ScaleType, alpha: Anim<f32>, dim: Anim<f32>) -> Result<Self> {
        let mut video_file = NamedTempFile::new()?;
        video_file.write_all(&data)?;
        drop(data);
        let video = open_video(video_file.path().as_os_str().to_str().unwrap())?;
        let duration = video.duration();
        let (w, h) = video.size();

        let mut material = load_material(
            shader::VERTEX,
            shader::FRAGMENT,
            MaterialParams {
                pipeline_params: PipelineParams::default(),
                uniforms: vec![
                    ("u_r_coeff".to_owned(), UniformType::Float3),
                    ("u_g_coeff".to_owned(), UniformType::Float3),
                    ("u_b_coeff".to_owned(), UniformType::Float3),
                    ("u_y_range".to_owned(), UniformType::Float2),
                ],
                textures: vec!["tex_y".to_owned(), "tex_u".to_owned(), "tex_v".to_owned()],
            },
        )?;
        let color = video.color();
        apply_color(&mut material, color);
        let tex_y = new_tex(w, h);
        let tex_u = new_tex(w / 2, h / 2);
        let tex_v = new_tex(w / 2, h / 2);
        material.set_texture("tex_y", tex_y);
        material.set_texture("tex_u", tex_u);
        material.set_texture("tex_v", tex_v);

        Ok(Self {
            video,
            video_file,

            material,
            tex_y,
            tex_u,
            tex_v,
            tex_width: w,
            tex_height: h,
            color,

            start_time,
            duration,
            last_pts: -1,
            scale_type,
            alpha,
            dim,
        })
    }

    pub fn video_file(&self) -> &NamedTempFile {
        &self.video_file
    }

    /// 「谱面倒放」：把出现时刻与淡入淡出翻到 `total - t`。
    ///
    /// 画面本身倒不过来（解码器只会往前往后逐帧走），所以只镜像它出现在哪一段：
    /// 倒放视频里这段画面仍按正序播，位置和透明度与谱面其余部分对齐。
    pub fn reverse(&mut self, total: f64) {
        self.start_time = total - self.start_time - self.duration;
        self.alpha.reverse(total);
        self.dim.reverse(total);
    }

    /// 这段视频最晚的出场时刻，倒放选址用。
    pub fn max_time(&self) -> f64 {
        (self.start_time + self.duration)
            .max(self.alpha.max_time())
            .max(self.dim.max_time())
    }

    pub fn update(&mut self, t: f64) -> Result<()> {
        if !(0f64..self.duration).contains(&(t - self.start_time)) {
            return Ok(());
        }
        self.alpha.set_time(t);
        self.dim.set_time(t);

        // 分辨率 / 色彩元数据可能在播放中变化（R21）：先重建纹理与矩阵，再上传新帧。
        let (w, h) = self.video.size();
        if w != self.tex_width || h != self.tex_height {
            self.tex_y = new_tex(w, h);
            self.tex_u = new_tex(w / 2, h / 2);
            self.tex_v = new_tex(w / 2, h / 2);
            self.material.set_texture("tex_y", self.tex_y);
            self.material.set_texture("tex_u", self.tex_u);
            self.material.set_texture("tex_v", self.tex_v);
            self.tex_width = w;
            self.tex_height = h;
            self.last_pts = -1;
        }
        let color = self.video.color();
        if color != self.color {
            apply_color(&mut self.material, color);
            self.color = color;
        }

        // 三个纹理句柄是 `Copy`，先取出来，避免在闭包里同时可变借用 `self.video`。
        let tex_y = self.tex_y;
        let tex_u = self.tex_u;
        let tex_v = self.tex_v;
        let ts = self.video.timestamp_of(t - self.start_time);
        let mut last = self.last_pts;

        self.video.frame_at(ts, &mut |y, u, v, pts| {
            // 同一个 pts 不重复上传：画面静止时省下三次 texture upload。
            if last == pts || pts < 0 {
                return;
            }
            last = pts;
            let ctx = unsafe { get_internal_gl() }.quad_context;
            tex_y.raw_miniquad_texture_handle().update(ctx, y);
            tex_u.raw_miniquad_texture_handle().update(ctx, u);
            tex_v.raw_miniquad_texture_handle().update(ctx, v);
        });
        self.last_pts = last;

        Ok(())
    }

    pub fn render(&self, t: f64, aspect_ratio: f32, color: Color, line_scale: Option<(f32, f32, u8, u8)>) {
        if !(0f64..self.duration).contains(&(t - self.start_time)) {
            return;
        }
        gl_use_material(self.material);
        let top = 1. / aspect_ratio;
        let r = Rect::new(-1., -top, 2., top * 2.);
        let s = source_of_image(&self.tex_y, r, self.scale_type).unwrap_or_else(|| Rect::new(0., 0., 1., 1.));
        let dim = 1. - self.dim.now();
        let color = Color::new(dim * color.r, dim * color.g, dim * color.b, self.alpha.now_opt().unwrap_or(1.) * color.a);

        let (r, s) = if let Some((sx, sy, mode_x, mode_y)) = line_scale {
            match (mode_x, mode_y) {
                (0, 0) => (r, s),
                _ => {
                    let mut r = r;
                    let mut s = s;

                    // Scale mode: scale vertices, mirror with negative values
                    if mode_x == 1 {
                        r = Rect::new(r.x, r.y, r.w * sx.abs(), r.h);
                        if sx < 0. {
                            s = Rect::new(s.right(), s.y, -s.w, s.h);
                        }
                    }
                    if mode_y == 1 {
                        r = Rect::new(r.x, r.y, r.w, r.h * sy.abs());
                        if sy < 0. {
                            s = Rect::new(s.x, s.bottom(), s.w, -s.h);
                        }
                    }

                    // Clip mode: clip both vertices and texture proportionally
                    if mode_x == 2 {
                        let clip = sx.abs().min(1.0);
                        let offset_r = r.w * (1.0 - clip) / 2.0;
                        let offset_s = s.w * (1.0 - clip) / 2.0;
                        r = Rect::new(r.x + offset_r, r.y, r.w * clip, r.h);
                        s = Rect::new(s.x + offset_s, s.y, s.w * clip, s.h);
                        if sx < 0. {
                            s = Rect::new(s.right(), s.y, -s.w, s.h);
                        }
                    }
                    if mode_y == 2 {
                        let clip = sy.abs().min(1.0);
                        let offset_r = r.h * (1.0 - clip) / 2.0;
                        let offset_s = s.h * (1.0 - clip) / 2.0;
                        r = Rect::new(r.x, r.y + offset_r, r.w, r.h * clip);
                        s = Rect::new(s.x, s.y + offset_s, s.w, s.h * clip);
                        if sy < 0. {
                            s = Rect::new(s.x, s.bottom(), s.w, -s.h);
                        }
                    }

                    (r, s)
                }
            }
        } else {
            (r, s)
        };

        let vertices = [
            Vertex::new(r.x, r.y, 0., s.x, s.y, color),
            Vertex::new(r.right(), r.y, 0., s.right(), s.y, color),
            Vertex::new(r.x, r.bottom(), 0., s.x, s.bottom(), color),
            Vertex::new(r.right(), r.bottom(), 0., s.right(), s.bottom(), color),
        ];
        let gl = unsafe { get_internal_gl() }.quad_gl;
        gl.draw_mode(DrawMode::Triangles);
        gl.geometry(&vertices, &[0, 2, 3, 0, 1, 3]);
        gl_use_default_material();
    }

    pub fn reset(&mut self) -> Result<()> {
        // 只需要让下一帧重新上传：后端自己按时间戳定位，不必显式 seek 到 0。
        self.last_pts = -1;
        Ok(())
    }
}

mod shader {
    pub const VERTEX: &str = r#"#version 100
attribute vec3 position;
attribute vec2 texcoord;
attribute vec4 color0;

varying lowp vec2 uv;
varying lowp vec4 color;

uniform mat4 Model;
uniform mat4 Projection;

void main() {
    gl_Position = Projection * Model * vec4(position, 1);
    color = color0 / 255.0;
    uv = texcoord;
}"#;

    pub const FRAGMENT: &str = r#"#version 100
precision lowp float;

varying lowp vec4 color;
varying lowp vec2 uv;

uniform sampler2D tex_y;
uniform sampler2D tex_u;
uniform sampler2D tex_v;

uniform vec3 u_r_coeff;
uniform vec3 u_g_coeff;
uniform vec3 u_b_coeff;
uniform vec2 u_y_range;

void main() {
    float clamp = step(uv.x, 1.0) * step(0.0, uv.x) * step(uv.y, 1.0) * step(0.0, uv.y);
    vec3 yuv = vec3(
        texture2D(tex_y, uv).a * u_y_range.x + u_y_range.y,
        texture2D(tex_u, uv).a - 0.5,
        texture2D(tex_v, uv).a - 0.5
    );
    vec3 rgb = vec3(dot(yuv, u_r_coeff), dot(yuv, u_g_coeff), dot(yuv, u_b_coeff));

    gl_FragColor = vec4(rgb, 1.0) * color * clamp;
}"#;
}
