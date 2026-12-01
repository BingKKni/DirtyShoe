"""
Generates DirtyShoe's official 1280x400 golden-hour close-up 3D banner (banner.png).
100% programmatic Python (NumPy + Pillow): raytraced close-up striding legs from
.work/role_skin.png with DirtyShoe bottom-up dust, soft penumbra contact shadows,
shallow DOF sandstone floor, depth-interlocked DIRTY / SHOE typography,
volumetric ankle dust haze, and warm golden-hour bloom.
"""
import math
import random
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
SKIN_PATH = ROOT / ".work" / "role_skin.png"
IMAGES_DIR = ROOT / "images"
OUT_EN_PATH = IMAGES_DIR / "banner.png"
OUT_ZH_PATH = IMAGES_DIR / "banner_zh.png"

WIDTH, HEIGHT = 1280, 400
SSAA = 2

FONT_CANDIDATES_EN = [
    Path(r"C:\Windows\Fonts\SF-Pro-Display-Black.otf"),
    Path(r"C:\Windows\Fonts\NotoSans-Black.ttf"),
    Path(r"C:\Windows\Fonts\ariblk.ttf"),
    Path(r"C:\Windows\Fonts\arialbd.ttf"),
]

FONT_CANDIDATES_ZH = [
    Path(r"C:\Users\22309\AppData\Local\Microsoft\Windows\Fonts\SourceHanSansSC-Heavy.otf"),
    Path(r"C:\Users\22309\AppData\Local\Microsoft\Windows\Fonts\SourceHanSansSC-Bold.otf"),
    Path(r"C:\Windows\Fonts\msyhbd.ttc"),
    Path(r"C:\Windows\Fonts\simhei.ttf"),
]


def _pick_font(size: int, candidates=None) -> ImageFont.FreeTypeFont:
    for path in (candidates or FONT_CANDIDATES_EN):
        if path.is_file():
            return ImageFont.truetype(str(path), size)
    return ImageFont.load_default()


def rot_x(a: float) -> np.ndarray:
    c, s = math.cos(a), math.sin(a)
    return np.array([[1, 0, 0], [0, c, -s], [0, s, c]], dtype=np.float32)


def rot_y(a: float) -> np.ndarray:
    c, s = math.cos(a), math.sin(a)
    return np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]], dtype=np.float32)


def rot_z(a: float) -> np.ndarray:
    c, s = math.cos(a), math.sin(a)
    return np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]], dtype=np.float32)


def make_euler(rx=0.0, ry=0.0, rz=0.0) -> np.ndarray:
    return rot_y(ry) @ rot_x(rx) @ rot_z(rz)


def _crop(skin_arr, x, y, w, h, flip_x=False, flip_y=False):
    patch = skin_arr[y:y + h, x:x + w].copy()
    if flip_x:
        patch = patch[:, ::-1]
    if flip_y:
        patch = patch[::-1, :]
    return patch


def extract_mc_box_faces(skin_arr, u, v, w, h, d):
    return {
        1: _crop(skin_arr, u, v + d, d, h, flip_x=False),            # -X
        4: _crop(skin_arr, u + d, v + d, w, h, flip_x=False),        # +Z front
        0: _crop(skin_arr, u + d + w, v + d, d, h, flip_x=True),     # +X
        5: _crop(skin_arr, u + 2 * d + w, v + d, w, h, flip_x=True), # -Z back
        2: _crop(skin_arr, u + d, v, w, d, flip_y=False),            # +Y top
        3: _crop(skin_arr, u + d + w, v, w, d, flip_y=True),         # -Y bottom
    }


def apply_dirt_to_faces(faces, seed=101, intensity=1.18, start_frac=0.46):
    mud_palette = [
        (110, 82, 54), (132, 99, 64), (86, 62, 40),
        (152, 118, 78), (70, 52, 36), (170, 134, 88),
    ]
    rng = random.Random(seed)
    out = {}
    for fid, tex in faces.items():
        t = tex.copy()
        th, tw = t.shape[:2]
        if fid == 3:
            for y in range(th):
                for x in range(tw):
                    if t[y, x, 3] < 20:
                        continue
                    tint = rng.choice(mud_palette)
                    amt = min(0.92, rng.uniform(0.68, 0.88) * intensity)
                    t[y, x, :3] = np.clip(t[y, x, :3] * (1 - amt) + np.array(tint) * amt, 0, 255).astype(np.uint8)
        elif fid in (0, 1, 4, 5):
            sy = int(th * start_frac)
            for y in range(sy, th):
                prog = (y - sy) / max(1, (th - 1 - sy))
                for x in range(tw):
                    if t[y, x, 3] < 20:
                        continue
                    chance = (0.14 + 0.88 * (prog ** 1.35)) * intensity
                    if y >= th - 2:
                        chance = max(chance, 0.94 * min(1.0, intensity))
                    if rng.random() < chance:
                        tint = rng.choice(mud_palette)
                        amt = min(0.90, (rng.uniform(0.22, 0.42) + 0.52 * (prog ** 1.15)) * intensity)
                        t[y, x, :3] = np.clip(t[y, x, :3] * (1 - amt) + np.array(tint) * amt, 0, 255).astype(np.uint8)
        out[fid] = t
    return out


def make_solid_faces(color_rgba):
    arr = np.broadcast_to(np.array(color_rgba, dtype=np.uint8), (2, 2, 4)).copy()
    return {fid: arr for fid in range(6)}


class OrientedBox:
    def __init__(self, center, half_size, rot_mat, faces, is_outer=False, cast_shadow=True, emissive=0.0):
        self.center = np.asarray(center, dtype=np.float32)
        self.half = np.asarray(half_size, dtype=np.float32)
        self.R = np.asarray(rot_mat, dtype=np.float32)
        self.RT = self.R.T.copy()
        self.faces = faces
        self.is_outer = is_outer
        self.cast_shadow = cast_shadow
        self.emissive = emissive


def build_scene(skin_arr: np.ndarray) -> list[OrientedBox]:
    boxes: list[OrientedBox] = []
    root_p = np.array([4.2, 0.2, 0.0], dtype=np.float32)
    root_R = rot_y(-0.68)

    def add_part(base_uv, outer_uv, size_whd, pivot_local, offset_from_pivot, part_rot, dirt_seed=None, dirt_start=0.46):
        w, h, d = size_whd
        R_world = root_R @ part_rot
        c_local = np.asarray(pivot_local, dtype=np.float32) + part_rot @ np.asarray(offset_from_pivot, dtype=np.float32)
        c_world = root_p + root_R @ c_local
        half = np.array([w, h, d], dtype=np.float32) * 0.5

        faces = extract_mc_box_faces(skin_arr, base_uv[0], base_uv[1], w, h, d)
        if dirt_seed is not None:
            faces = apply_dirt_to_faces(faces, seed=dirt_seed, intensity=1.18, start_frac=dirt_start)
        boxes.append(OrientedBox(c_world, half, R_world, faces, is_outer=False))

        if outer_uv is not None:
            ofaces = extract_mc_box_faces(skin_arr, outer_uv[0], outer_uv[1], w, h, d)
            if any(np.any(f[:, :, 3] > 20) for f in ofaces.values()):
                if dirt_seed is not None:
                    ofaces = apply_dirt_to_faces(ofaces, seed=dirt_seed + 77, intensity=1.18, start_frac=dirt_start)
                boxes.append(OrientedBox(c_world, half + 0.28, R_world, ofaces, is_outer=True))

    hip_y = 11.4
    r_leg_rot = make_euler(rx=-0.42, ry=0.06, rz=-0.13)
    l_leg_rot = make_euler(rx=0.38, ry=-0.05, rz=0.11)
    torso_rot = make_euler(rx=0.08, ry=-0.04)
    r_arm_rot = make_euler(rx=0.40, rz=-0.14)
    l_arm_rot = make_euler(rx=-0.38, rz=0.14)

    add_part((0, 16), (0, 32), (4, 12, 4), (-2.15, hip_y, 0.0), (0.0, -6.0, 0.0), r_leg_rot, dirt_seed=219, dirt_start=0.46)
    add_part((16, 48), (0, 48), (4, 12, 4), (2.15, hip_y, 0.0), (0.0, -6.0, 0.0), l_leg_rot, dirt_seed=713, dirt_start=0.48)
    add_part((16, 16), (16, 32), (8, 12, 4), (0.0, hip_y, 0.0), (0.0, 6.0, 0.0), torso_rot)
    add_part((40, 16), (40, 32), (3, 12, 4), (-5.5, hip_y + 10.5, 0.0), (0.0, -4.5, 0.0), r_arm_rot)
    add_part((32, 48), (48, 48), (3, 12, 4), (5.5, hip_y + 10.5, 0.0), (0.0, -4.5, 0.0), l_arm_rot)

    # Kicked-up 3D dust cube particles around the striding heels
    dust_palette = [
        (248, 224, 174, 255), (228, 192, 134, 255), (192, 148, 94, 255),
        (148, 108, 66, 255), (112, 82, 50, 255),
    ]
    rng = random.Random(101)
    for _ in range(56):
        u = max(-1.2, min(1.2, rng.gauss(0.0, 0.45)))
        v = min(1.3, abs(rng.gauss(0.0, 0.42)))
        w = max(-1.2, min(1.2, rng.gauss(0.0, 0.45)))
        px = 4.0 + u * 10.5
        py = 0.45 + v * 5.8
        pz = 0.8 + w * 7.0
        s = rng.uniform(0.14, 0.42) * (1.15 - 0.35 * min(1.0, v))
        rot = make_euler(rng.uniform(0, 3.14), rng.uniform(0, 3.14), rng.uniform(0, 3.14))
        boxes.append(OrientedBox((px, py, pz), (s, s, s), rot, make_solid_faces(rng.choice(dust_palette)), cast_shadow=False, emissive=0.36))

    return boxes


def render_layers(boxes: list[OrientedBox]):
    W, H = WIDTH * SSAA, HEIGHT * SSAA
    cam_pos = np.array([-1.2, 6.2, 28.0], dtype=np.float32)
    cam_target = np.array([1.8, 5.8, 0.0], dtype=np.float32)
    fwd = cam_target - cam_pos
    fwd /= np.linalg.norm(fwd)
    right = np.cross(fwd, np.array([0.0, 1.0, 0.0], dtype=np.float32))
    right /= np.linalg.norm(right)
    up = np.cross(right, fwd)

    # Dutch camera tilt matching icon.png kinetic stride
    roll = math.radians(5.5)
    c, s = math.cos(roll), math.sin(roll)
    right, up = right * c + up * s, -right * s + up * c

    tan_half = math.tan(math.radians(29.0) * 0.5)
    xs = np.linspace(-1.0, 1.0, W, dtype=np.float32) * (W / H) * tan_half
    ys = np.linspace(1.0, -1.0, H, dtype=np.float32) * tan_half
    gx, gy = np.meshgrid(xs, ys)

    rd = fwd[None, None, :] + gx[:, :, None] * right[None, None, :] + gy[:, :, None] * up[None, None, :]
    rd /= np.linalg.norm(rd, axis=-1, keepdims=True)
    N = H * W
    rd_flat = rd.reshape(N, 3)
    ro_flat = np.broadcast_to(cam_pos, (N, 3))

    sun_d = np.array([0.78, 0.50, 0.38], dtype=np.float32)
    sun_d /= np.linalg.norm(sun_d)
    sun_c = np.array([1.24, 0.98, 0.72], dtype=np.float32)
    amb_t = np.array([0.56, 0.48, 0.52], dtype=np.float32)
    amb_b = np.array([0.50, 0.34, 0.22], dtype=np.float32)
    rim_d = np.array([-0.80, 0.22, -0.55], dtype=np.float32)
    rim_d /= np.linalg.norm(rim_d)
    rim_c = np.array([0.52, 0.36, 0.56], dtype=np.float32)

    s_u = np.cross(sun_d, np.array([0.0, 1.0, 0.0], dtype=np.float32))
    s_u /= np.linalg.norm(s_u)
    s_v = np.cross(sun_d, s_u)
    shadow_dirs = [sun_d]
    for k in range(3):
        ang = 2.0 * math.pi * k / 3.0
        dj = sun_d + (math.cos(ang) * s_u + math.sin(ang) * s_v) * 0.14
        dj /= np.linalg.norm(dj)
        shadow_dirs.append(dj)

    casters = [b for b in boxes if b.cast_shadow and not b.is_outer]

    def trace_soft_shadow(pts, nrms):
        s_ro = pts + nrms * 0.06
        acc = np.zeros(len(pts), dtype=np.float32)
        for sd in shadow_dirs:
            s_rd = np.broadcast_to(sd, s_ro.shape)
            hit_any = np.zeros(len(pts), dtype=bool)
            for box in casters:
                oc = s_ro - box.center
                lo = oc @ box.R
                ld = s_rd @ box.R
                inv_d = np.where(np.abs(ld) > 1e-7, 1.0 / np.where(np.abs(ld) > 1e-7, ld, 1e-7), 1e9)
                t0 = (-box.half - lo) * inv_d
                t1 = (box.half - lo) * inv_d
                hit_any |= (np.min(np.maximum(t0, t1), axis=1) >= np.maximum(np.max(np.minimum(t0, t1), axis=1), 0.02))
            acc += np.where(hit_any, 0.0, 1.0)
        return 0.42 + 0.58 * (acc / len(shadow_dirs))

    # 1. Golden-hour twilight-to-amber sky + DOF warm sandstone floor
    u = np.linspace(0, 1, W, dtype=np.float32)[None, :]
    v = np.linspace(0, 1, H, dtype=np.float32)[:, None]
    tl = np.array([0.40, 0.31, 0.38], dtype=np.float32)
    tr = np.array([0.99, 0.80, 0.50], dtype=np.float32)
    bl = np.array([0.74, 0.50, 0.36], dtype=np.float32)
    br = np.array([1.00, 0.88, 0.64], dtype=np.float32)
    top = tl * (1 - u[:, :, None]) + tr * u[:, :, None]
    bot = bl * (1 - u[:, :, None]) + br * u[:, :, None]
    bg_rgb = np.clip(top * (1 - v[:, :, None] ** 0.85) + bot * (v[:, :, None] ** 0.85), 0, 1).reshape(N, 3)

    valid_fl = rd_flat[:, 1] < -1e-4
    t_fl = np.where(valid_fl, -ro_flat[:, 1] / np.where(valid_fl, rd_flat[:, 1], -1.0), 1e9)
    fl_mask = valid_fl & (t_fl > 0.05) & (t_fl < 320.0)
    if np.any(fl_mask):
        fi = np.nonzero(fl_mask)[0]
        p_fl = ro_flat[fi] + rd_flat[fi] * t_fl[fi, None]
        bx = np.floor(p_fl[:, 0] * 0.45).astype(np.int32)
        bz = np.floor(p_fl[:, 2] * 0.45).astype(np.int32)
        h_val = ((bx * 73856093) ^ (bz * 19349663)) & 255
        var = (h_val.astype(np.float32) / 255.0 - 0.5) * 0.085
        alb_fl = np.clip(np.array([0.82, 0.59, 0.34], dtype=np.float32)[None, :] + var[:, None], 0, 1)
        n_fl = np.broadcast_to(np.array([0.0, 1.0, 0.0], dtype=np.float32), p_fl.shape)
        sh_fl = trace_soft_shadow(p_fl, n_fl)
        lit_fl = alb_fl * (amb_t[None, :] * 0.65 + amb_b[None, :] * 0.35 + sun_c[None, :] * (float(sun_d[1]) * sh_fl)[:, None])
        fog_t = np.clip((t_fl[fi] - 22.0) / 54.0, 0.0, 1.0) ** 0.85
        bg_rgb[fi] = np.clip(lit_fl * (1.0 - fog_t[:, None]) + bg_rgb[fi] * fog_t[:, None], 0.0, 1.0)

    bg_im = Image.fromarray(np.clip(bg_rgb.reshape(H, W, 3) * 255.0, 0, 255).astype(np.uint8), "RGB")
    bg_im = bg_im.filter(ImageFilter.GaussianBlur(radius=3.0 * SSAA)).resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS)

    # 2. Foreground close-up striding legs & 3D dust cubes
    best_t = np.full(N, 1e9, dtype=np.float32)
    hit_col = np.zeros((N, 4), dtype=np.float32)
    hit_nrm = np.zeros((N, 3), dtype=np.float32)
    hit_em = np.zeros(N, dtype=np.float32)
    hit_mask = np.zeros(N, dtype=bool)

    for box in boxes:
        oc = ro_flat - box.center
        lo = oc @ box.R
        ld = rd_flat @ box.R
        inv_d = np.where(np.abs(ld) > 1e-7, 1.0 / np.where(np.abs(ld) > 1e-7, ld, 1e-7), 1e9)
        t0 = (-box.half - lo) * inv_d
        t1 = (box.half - lo) * inv_d
        t_enter = np.max(np.minimum(t0, t1), axis=1)
        t_exit = np.min(np.maximum(t0, t1), axis=1)
        valid = (t_exit >= np.maximum(t_enter, 0.001)) & (t_enter < best_t)
        if not np.any(valid):
            continue
        idx = np.nonzero(valid)[0]
        te = t_enter[idx]
        p_loc = lo[idx] + ld[idx] * te[:, None]
        rel = np.abs(p_loc) / np.maximum(box.half[None, :], 1e-6)
        axis = np.argmax(rel, axis=1)
        sign = np.take_along_axis(p_loc, axis[:, None], axis=1)[:, 0] >= 0.0
        fid = axis * 2 + np.where(sign, 0, 1)

        nx = (p_loc[:, 0] / box.half[0] + 1.0) * 0.5
        ny = (1.0 - p_loc[:, 1] / box.half[1]) * 0.5
        nz = (p_loc[:, 2] / box.half[2] + 1.0) * 0.5
        u_c = np.clip(np.where((fid == 0) | (fid == 1), nz, nx), 0.0, 0.9999)
        v_c = np.clip(np.where((fid == 2) | (fid == 3), nz, ny), 0.0, 0.9999)

        sampled = np.zeros((len(idx), 4), dtype=np.float32)
        for f in range(6):
            mf = fid == f
            if not np.any(mf):
                continue
            tex = box.faces[f]
            th, tw = tex.shape[:2]
            sampled[mf] = tex[np.clip((v_c[mf] * th).astype(np.int32), 0, th - 1), np.clip((u_c[mf] * tw).astype(np.int32), 0, tw - 1)]

        opaque = sampled[:, 3] > 20.0
        if not np.any(opaque):
            continue
        hit_idx = idx[opaque]
        fid_ok = fid[opaque]
        n_loc = np.zeros((len(hit_idx), 3), dtype=np.float32)
        n_loc[fid_ok == 0, 0] = 1.0
        n_loc[fid_ok == 1, 0] = -1.0
        n_loc[fid_ok == 2, 1] = 1.0
        n_loc[fid_ok == 3, 1] = -1.0
        n_loc[fid_ok == 4, 2] = 1.0
        n_loc[fid_ok == 5, 2] = -1.0
        best_t[hit_idx] = te[opaque]
        hit_col[hit_idx] = sampled[opaque] / 255.0
        hit_nrm[hit_idx] = n_loc @ box.RT
        hit_em[hit_idx] = box.emissive
        hit_mask[hit_idx] = True

    fg_rgba = np.zeros((N, 4), dtype=np.float32)
    if np.any(hit_mask):
        hi = np.nonzero(hit_mask)[0]
        p_hit = ro_flat[hi] + rd_flat[hi] * best_t[hi, None]
        nrm = hit_nrm[hi]
        alb = hit_col[hi, :3]
        em = hit_em[hi]
        v_dir = -rd_flat[hi]

        sh_fg = trace_soft_shadow(p_hit, nrm)
        ndotl = np.clip(np.sum(nrm * sun_d[None, :], axis=1), 0.0, 1.0)
        hemi = (nrm[:, 1] * 0.5 + 0.5)[:, None]
        ambient = amb_b[None, :] * (1.0 - hemi) + amb_t[None, :] * hemi
        ao = np.clip(0.84 + 0.16 * np.clip(p_hit[:, 1] / 4.0, 0.0, 1.0), 0.78, 1.0)

        ndotr = np.clip(np.sum(nrm * rim_d[None, :], axis=1), 0.0, 1.0)
        fresnel = np.clip(1.0 - np.abs(np.sum(nrm * v_dir, axis=1)), 0.0, 1.0) ** 2.2
        rim_term = (0.30 * ndotr + 0.70 * fresnel * (0.30 + 0.70 * ndotr))[:, None] * rim_c[None, :]

        lit = alb * (ambient * ao[:, None] + sun_c[None, :] * (ndotl * sh_fg)[:, None] + rim_term)
        lit = lit * (1.0 - em[:, None]) + alb * em[:, None] * 1.12
        fg_rgba[hi, :3] = np.clip(lit, 0.0, 1.0)
        fg_rgba[hi, 3] = hit_col[hi, 3]

    fg_im = Image.fromarray(np.clip(fg_rgba.reshape(H, W, 4) * 255.0, 0, 255).astype(np.uint8), "RGBA")
    fg_im = fg_im.resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS)
    return bg_im, fg_im


def render_gradient_word(text: str, font_size: int, top_rgba, mid_rgba, bot_rgba, tracking: int = -4, font_candidates=None):
    """Render super-crisp 2x supersampled gradient typography with custom tracking."""
    s = 2
    font = _pick_font(font_size * s, font_candidates)
    advances = []
    for ch in text:
        bb = font.getbbox(ch)
        advances.append((ch, bb[0], bb[1], bb[2], bb[3]))

    pad = 12 * s
    total_w = sum((x2 - x1) for _, x1, _, x2, _ in advances) + tracking * s * (len(text) - 1) + pad * 2
    full_bb = font.getbbox(text)
    h = (full_bb[3] - full_bb[1]) + pad * 2
    mask = Image.new("L", (total_w, h), 0)
    md = ImageDraw.Draw(mask)
    cx = pad
    base_y = pad - full_bb[1]
    for ch, x1, y1, x2, y2 in advances:
        md.text((cx - x1, base_y), ch, font=font, fill=255)
        cx += (x2 - x1) + tracking * s

    m_arr = np.array(mask, dtype=np.float32) / 255.0
    ys = np.nonzero(m_arr > 0.02)[0]
    y_min, y_max = (int(ys.min()), int(ys.max())) if len(ys) else (0, h - 1)
    t = np.clip((np.arange(h, dtype=np.float32) - y_min) / max(1, (y_max - y_min)), 0.0, 1.0)
    top = np.array(top_rgba, dtype=np.float32)
    mid = np.array(mid_rgba, dtype=np.float32)
    bot = np.array(bot_rgba, dtype=np.float32)

    grad = np.zeros((h, 4), dtype=np.float32)
    m1 = t <= 0.68
    t1 = np.where(m1, t / 0.68, 0.0)[:, None]
    t2 = np.where(~m1, (t - 0.68) / 0.32, 0.0)[:, None]
    grad[m1] = top * (1 - t1[m1]) + mid * t1[m1]
    grad[~m1] = mid * (1 - t2[~m1]) + bot * t2[~m1]

    out = np.zeros((h, total_w, 4), dtype=np.uint8)
    out[:, :, :3] = np.clip(grad[:, None, :3], 0, 255).astype(np.uint8)
    out[:, :, 3] = np.clip(m_arr * grad[:, None, 3], 0, 255).astype(np.uint8)
    return Image.fromarray(out, "RGBA").resize((total_w // s, h // s), Image.Resampling.LANCZOS)


def add_radial_glow(canvas_rgb: np.ndarray, cx, cy, rx, ry, color_rgb, strength, power=1.5):
    H, W = canvas_rgb.shape[:2]
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    dist = np.sqrt(((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2)
    falloff = np.clip(1.0 - dist, 0.0, 1.0) ** power * strength
    col = np.array(color_rgb, dtype=np.float32)[None, None, :]
    return np.clip(canvas_rgb * (1.0 - falloff[:, :, None]) + col * falloff[:, :, None], 0, 255)


def compose_variant(bg_im: Image.Image, fg_im: Image.Image, shadow_layer: Image.Image, left_word: str, right_word: str, font_size: int, tracking: int, left_xy, right_y: int, right_margin: int, font_candidates, out_path: Path):
    canvas = bg_im.convert("RGBA")

    left_im = render_gradient_word(
        left_word, font_size,
        top_rgba=(255, 253, 247, 248),
        mid_rgba=(252, 228, 184, 232),
        bot_rgba=(217, 163, 100, 178),
        tracking=tracking,
        font_candidates=font_candidates,
    )
    right_im = render_gradient_word(
        right_word, font_size,
        top_rgba=(255, 253, 247, 244),
        mid_rgba=(255, 240, 206, 226),
        bot_rgba=(232, 184, 114, 170),
        tracking=tracking,
        font_candidates=font_candidates,
    )
    canvas.alpha_composite(left_im, left_xy)
    canvas.alpha_composite(right_im, (WIDTH - right_margin - right_im.width, right_y))

    # Soft shadow cast by foreground legs directly onto the background title
    canvas.alpha_composite(shadow_layer, (-14, 8))

    # Crisp close-up striding legs & 3D dust cubes stepping IN FRONT OF the title
    canvas.alpha_composite(fg_im, (0, 0))

    # Post-processing: volumetric golden ankle dust haze + warm top-right sunset bloom + subtle cinema grain
    arr = np.array(canvas.convert("RGB"), dtype=np.float32)
    arr = add_radial_glow(arr, cx=740, cy=362, rx=285, ry=108, color_rgb=(246, 200, 128), strength=0.46, power=1.75)
    arr = add_radial_glow(arr, cx=1260, cy=10, rx=460, ry=320, color_rgb=(255, 240, 198), strength=0.38, power=1.85)

    rng = np.random.default_rng(2026)
    noise = rng.normal(0.0, 3.2, arr.shape).astype(np.float32)
    arr = np.clip(arr + noise, 0, 255).astype(np.uint8)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    final = Image.fromarray(arr, "RGB")
    final.save(out_path)
    print(f"Saved banner to {out_path} ({final.size[0]}x{final.size[1]})")


def main():
    with Image.open(SKIN_PATH) as raw:
        skin_arr = np.array(raw.convert("RGBA"))

    boxes = build_scene(skin_arr)
    bg_im, fg_im = render_layers(boxes)

    fg_alpha = fg_im.getchannel("A")
    shadow_layer = Image.new("RGBA", (WIDTH, HEIGHT), (24, 12, 6, 0))
    shadow_alpha = fg_alpha.filter(ImageFilter.GaussianBlur(radius=14)).point(lambda a: int(a * 0.30))
    shadow_layer.putalpha(shadow_alpha)

    # English banner: DIRTY / SHOE
    compose_variant(
        bg_im, fg_im, shadow_layer,
        left_word="DIRTY", right_word="SHOE",
        font_size=146, tracking=-4,
        left_xy=(42, 102), right_y=148, right_margin=42,
        font_candidates=FONT_CANDIDATES_EN,
        out_path=OUT_EN_PATH,
    )

    # Chinese banner: 物理 / 灰尘 (exact same scene, only replacing the title text!)
    compose_variant(
        bg_im, fg_im, shadow_layer,
        left_word="物理", right_word="灰尘",
        font_size=172, tracking=16,
        left_xy=(76, 86), right_y=130, right_margin=64,
        font_candidates=FONT_CANDIDATES_ZH,
        out_path=OUT_ZH_PATH,
    )


if __name__ == "__main__":
    main()
