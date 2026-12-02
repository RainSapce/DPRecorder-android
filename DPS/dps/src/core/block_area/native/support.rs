//! 高性能噪域裁剪：照抄 Phira-Pro 的 `prpr/src/core/block_support.rs`。
//!
//! 最终掩码的**保守支持域**（不是源矩形的支持域）：位移、减算、膨胀、ready 处理
//! 都已经在掩码生成阶段跑完，所以只要看最终掩码上哪些像素非零就够了。
//!
//! 用它把硬件 scissor 收到「真正会画出像素的区域」，区域外的 fragment 根本不进
//! 片元着色器。这不改画质：被 scissor 拒绝的像素在最终掩码上为 0，原着色器对
//! 它们的输出也是 0 / discard。
//!
//! * active 层：像素 RGB 非零、或 aux 的 R/G 任一非零就认为可能有输出
//!   （ready 只贡献 `|aux.r-aux.g|*aux.b`，这里取 R/G 并集更宽 ⇒ 保守）；
//! * disabled 层：`p[3] != 0` 就认为可能有输出。
//!
//! [`Bounds::uv`] 额外加 4 个 texel 的 guard：线性采样有半 texel 支持，
//! `basePixelUV` 又会 floor 到 2 texel 单元，4 texel 同时覆盖两者并留舍入余量。

/// 最终掩码的保守包围盒（半开区间：`x0..x1`、`y0..y1`）。
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Bounds {
    x0: usize,
    y0: usize,
    x1: usize,
    y1: usize,
}

impl Bounds {
    /// 把 `(x, y)` 这个像素并进包围盒。
    fn include(bounds: &mut Option<Self>, x: usize, y: usize) {
        if let Some(b) = bounds {
            b.x0 = b.x0.min(x);
            b.y0 = b.y0.min(y);
            b.x1 = b.x1.max(x + 1);
            b.y1 = b.y1.max(y + 1);
        } else {
            *bounds = Some(Self {
                x0: x,
                y0: y,
                x1: x + 1,
                y1: y + 1,
            });
        }
    }

    /// 归一化 UV（`[u0, v0, u1, v1]`），带 4 texel guard。
    pub fn uv(self, width: usize, height: usize) -> [f32; 4] {
        // 线性采样有半 texel 支持；`basePixelUV` floor 到 2 texel 单元。
        // 4 texel 同时覆盖两者并留舍入余量。
        const GUARD: usize = 4;
        [
            self.x0.saturating_sub(GUARD) as f32 / width as f32,
            self.y0.saturating_sub(GUARD) as f32 / height as f32,
            (self.x1 + GUARD).min(width) as f32 / width as f32,
            (self.y1 + GUARD).min(height) as f32 / height as f32,
        ]
    }
}

/// 按掩码 revision 缓存的支持域：revision 不变就直接用上次的结果，不重扫。
pub(super) struct Cache {
    key: Option<(u64, usize, usize)>,
    pub active: Option<Bounds>,
    pub disabled: Option<Bounds>,
}

impl Default for Cache {
    fn default() -> Self {
        Self {
            key: None,
            active: None,
            disabled: None,
        }
    }
}

impl Cache {
    /// 扫一遍掩码，算出两层的保守包围盒。
    ///
    /// `rgba` 是主掩码（RGB = active 覆盖、A = disabled 覆盖），`aux` 是辅助平面
    /// （R/G = ready 通道）。`revision` 不变时直接返回。
    ///（本地 `Masks` 只有一个 `revision` 同时管 `rgba` 与 `aux_rgba`，不像上游分两个。）
    pub fn update(&mut self, rgba: &[u8], aux: &[u8], width: usize, height: usize, revision: u64) {
        let key = (revision, width, height);
        if self.key == Some(key) {
            return;
        }
        assert_eq!(rgba.len(), width * height * 4);
        assert_eq!(aux.len(), rgba.len());
        self.active = None;
        self.disabled = None;
        for (y, (row, aux_row)) in rgba.chunks_exact(width * 4).zip(aux.chunks_exact(width * 4)).enumerate() {
            for (x, (p, a)) in row.chunks_exact(4).zip(aux_row.chunks_exact(4)).enumerate() {
                if p[3] != 0 {
                    Bounds::include(&mut self.disabled, x, y);
                }
                // ready 只贡献 |aux.r-aux.g|*aux.b，这里取 R/G 并集更宽 ⇒ 保守。
                // hover 是另一条路径，不进支持域。
                if p[..3] != [0, 0, 0] || a[..2] != [0, 0] {
                    Bounds::include(&mut self.active, x, y);
                }
            }
        }
        self.key = Some(key);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn support_contains_linear_and_two_texel_point_cells_at_every_edge() {
        for (w, h) in [(2, 2), (6, 10), (480, 300)] {
            for (x, y) in [(0, 0), (1, 1), (w / 2, h / 2), (w - 1, h - 1)] {
                let mut rgba = vec![0; w * h * 4];
                let mut aux = rgba.clone();
                let i = (y * w + x) * 4;
                // 逐个通道隔离：0..3 是 rgba，4..5 是 aux 的 R/G。
                for channel in 0..6 {
                    rgba.fill(0);
                    aux.fill(0);
                    if channel < 4 {
                        rgba[i + channel] = 1;
                    } else {
                        aux[i + channel - 4] = 1;
                    }
                    let mut cache = Cache::default();
                    cache.update(&rgba, &aux, w, h, 1);
                    let b = if channel == 3 { cache.disabled } else { cache.active }.unwrap().uv(w, h);
                    for (s, dimension, lo, hi) in [(x, w, b[0], b[2]), (y, h, b[1], b[3])] {
                        let cell = s / 2 * 2;
                        let expected_lo = ((s as f32 - 0.5).min(cell as f32) / dimension as f32).max(0.);
                        let expected_hi = ((s as f32 + 1.5).max((cell + 2) as f32) / dimension as f32).min(1.);
                        assert!(lo <= expected_lo && hi >= expected_hi);
                    }
                }
            }
        }
    }

    #[test]
    fn revision_invalidates_bounds_and_hover_does_not_define_field_support() {
        let mut rgba = vec![0; 8 * 8 * 4];
        let mut aux = rgba.clone();
        aux[3] = 255;
        let mut cache = Cache::default();
        cache.update(&rgba, &aux, 8, 8, 1);
        assert!(cache.active.is_none() && cache.disabled.is_none());
        rgba[(7 * 8 + 7) * 4] = 255;
        cache.update(&rgba, &aux, 8, 8, 2);
        assert!(cache.active.is_some());
        rgba.fill(0);
        cache.update(&rgba, &aux, 8, 8, 3);
        assert!(cache.active.is_none());
        aux[1] = 255;
        cache.update(&rgba, &aux, 8, 8, 4);
        assert!(cache.active.is_some());
    }
}
