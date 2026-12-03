"""Flat-page renderer and photometric scene composition.

The flat page is the physical page before the warp. It contains text lines, a grid/table, a
gradient, and simple vector images. The scene then applies the known warp, lighting, shadow,
background clutter, finger occluders, noise, and blur.
"""

from __future__ import annotations

import random
from dataclasses import dataclass
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

from config import Config, SampleSpec
from warp import WarpModel, build_warp

# Short, OCR-friendly sentences. Deterministic selection only; no external text corpus.
_SENTENCES = [
    "The reading room opened early and the shelves were still quiet.",
    "A curved page is a ruled surface, so straight rulings stay straight.",
    "Please return the borrowed volume to the front desk before noon.",
    "The light fell across the paper and made the letters easy to see.",
    "Every scan should preserve the order of the pages in the book.",
    "Careful calibration reduces the bow that remains after dewarping.",
    "The notes describe a method for measuring residual line curvature.",
    "A small amount of shadow near the binding is normal in photographs.",
    "The editor lets you drag the contour until it follows the page edge.",
    "Text near the gutter is stretched unless arc length is handled well.",
    "The archive stores one image for each page and a searchable index.",
    "We tested the pipeline on a mixture of clean and difficult samples.",
    "The camera was tilted slightly, so the top edge looked shorter.",
    "A steady hand and a flat surface give the cleanest capture.",
    "The report lists the errors for each difficulty tier separately.",
    "Long paragraphs are easier to read when the lines are evenly spaced.",
    "The binding casts a soft shadow over the inner margin of the page.",
    "Preserving fine detail matters more than smoothing the whole image.",
    "The next chapter covers lighting, focus, and exposure control.",
    "A synthetic page can be generated again from the same seed.",
]
_HEADINGS = [
    "Notes on Curved Page Capture",
    "Scanning Laboratory Report",
    "Geometry of a Bound Page",
    "Field Notes: Reading Room",
    "Dewarp Evaluation Log",
    "Practical Imaging Notes",
]
_WORDS = (
    "page curve line light shadow camera scan surface image measure margin "
    "binding text reader archive sample method error result detail focus "
    "paper edge geometry column table figure angle depth width height"
).split()
_GRID_WORDS = "alpha beta gamma delta epsilon zeta eta theta".split()


@dataclass
class FlatPage:
    rgb: np.ndarray
    lines: list[dict]
    text: str
    text_region: tuple[int, int, int, int]


@dataclass
class Scene:
    image: np.ndarray
    clean_warped: np.ndarray
    flat: np.ndarray
    mesh: np.ndarray
    contour: dict
    corners: dict
    gt: dict
    page_mask: np.ndarray
    model: WarpModel


def _font(path: Path, size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(str(path), size=max(8, int(size)))


def _add_paper_texture(rgb: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    h, w = rgb.shape[:2]
    small = rng.normal(0.0, 3.2, size=(max(2, h // 32), max(2, w // 32))).astype(np.float32)
    tex = cv2.resize(small, (w, h), interpolation=cv2.INTER_CUBIC)
    tex = cv2.GaussianBlur(tex, (0, 0), 1.2)
    out = rgb.astype(np.float32) + tex[..., None]
    return np.clip(out, 0, 255).astype(np.uint8)


def _make_body_lines(
    rng: random.Random,
    draw: ImageDraw.ImageDraw,
    font: ImageFont.FreeTypeFont,
    x0: int,
    max_width: int,
    count: int,
    y0: int,
    line_height: float,
) -> tuple[list[dict], int, str]:
    lines: list[dict] = []
    corpus = list(_SENTENCES)
    rng.shuffle(corpus)
    cursor = 0
    previous = ""
    for i in range(count):
        words = corpus[cursor % len(corpus)].rstrip(".").split()
        cursor += 1
        line = ""
        while words:
            candidate = (line + " " + words[0]).strip()
            if draw.textlength(candidate, font=font) > max_width and line:
                break
            line = candidate
            words.pop(0)
        if not line:
            line = " ".join(rng.sample(_WORDS, 3))
        # Occasionally add a word from the bank so adjacent lines are not all sentence starts.
        if rng.random() < 0.55:
            extra = " " + rng.choice(_WORDS)
            if draw.textlength(line + extra, font=font) <= max_width:
                line += extra
        if line == previous:
            line = line + " " + rng.choice(_WORDS)
        previous = line
        y = int(round(y0 + i * line_height))
        color = (28, 28, 34) if rng.random() < 0.92 else (66, 54, 48)
        draw.text((x0, y), line, font=font, fill=color)
        width = draw.textlength(line, font=font)
        lines.append(
            {
                "x0": int(x0),
                "x1": int(round(x0 + width)),
                "y": int(round(y + font.size * 0.58)),
                "text": line,
            }
        )
    text = "\n".join(line["text"] for line in lines)
    return lines, int(round(y0 + count * line_height)), text


def render_flat_page(spec: SampleSpec, config: Config, rng: random.Random | None = None) -> FlatPage:
    fw, fh = config.flat_width, config.flat_height
    rng = rng or random.Random(spec.seed ^ 0xA5A5A5A5)
    font_regular, font_bold = config.font_paths()
    body_size = max(13, int(round(fw * 0.0265)))
    title_size = max(20, int(round(fw * 0.044)))
    small_size = max(10, int(round(fw * 0.017)))
    body = _font(font_regular, body_size)
    title = _font(font_bold, title_size)
    small = _font(font_regular, small_size)

    tint = rng.choice([(249, 247, 240), (250, 249, 244), (246, 243, 232), (252, 250, 246)])
    img = Image.new("RGB", (fw, fh), tint)
    draw = ImageDraw.Draw(img)

    margin = int(round(fw * 0.085))
    text_width = fw - 2 * margin
    heading = rng.choice(_HEADINGS)
    draw.text((margin, int(fh * 0.045)), heading, font=title, fill=(22, 26, 32))
    subtitle = rng.choice(
        ["Department of Document Imaging", "Internal working note", "Prepared for review",
         "Field evaluation copy"]
    )
    draw.text((margin, int(fh * 0.105)), subtitle, font=small, fill=(90, 88, 84))
    draw.line(
        [(margin, int(fh * 0.128)), (fw - margin, int(fh * 0.128))],
        fill=(120, 118, 112),
        width=max(1, fw // 500),
    )

    body_top = int(fh * 0.155)
    line_height = body_size * 1.58
    line_count = 14
    lines, body_bottom, text = _make_body_lines(
        rng, draw, body, margin, text_width, line_count, body_top, line_height
    )

    # A ruled table/grid, to exercise non-text structure.
    grid_top = int(body_bottom + fh * 0.035)
    grid_h = int(fh * 0.125)
    cols = 3
    rows = 3
    cell_w = text_width / cols
    cell_h = grid_h / rows
    for c in range(cols + 1):
        x = margin + c * cell_w
        draw.line([(x, grid_top), (x, grid_top + grid_h)], fill=(84, 86, 92), width=1)
    for r in range(rows + 1):
        y = grid_top + r * cell_h
        draw.line([(margin, y), (fw - margin, y)], fill=(84, 86, 92), width=1)
    for r in range(rows):
        for c in range(cols):
            value = f"{rng.choice(_GRID_WORDS)} {rng.randint(10, 99)}"
            draw.text(
                (margin + c * cell_w + 7, grid_top + r * cell_h + 5),
                value,
                font=small,
                fill=(44, 46, 52),
            )

    # Gradient patch and a simple geometric "figure" side by side.
    patch_top = int(grid_top + grid_h + fh * 0.045)
    patch_h = int(fh * 0.115)
    patch_w = int(text_width * 0.42)
    c0 = np.array(rng.choice([(28, 92, 160), (160, 72, 32), (40, 122, 88)]), dtype=np.float32)
    c1 = np.array(rng.choice([(240, 178, 64), (214, 222, 236), (216, 92, 120)]), dtype=np.float32)
    ramp = np.linspace(0.0, 1.0, patch_w, dtype=np.float32)[None, :, None]
    grad = (c0[None, None, :] * (1 - ramp) + c1[None, None, :] * ramp)[0]
    grad_img = np.repeat(grad[None, :, :], patch_h, axis=0).astype(np.uint8)
    img.paste(Image.fromarray(grad_img), (margin, patch_top))
    draw.rectangle(
        [margin, patch_top, margin + patch_w, patch_top + patch_h],
        outline=(70, 72, 78),
        width=1,
    )
    draw.text(
        (margin, patch_top + patch_h + 4), "Figure 1: tonal gradient", font=small,
        fill=(80, 80, 84)
    )

    fig_x0 = margin + patch_w + int(fw * 0.045)
    fig_y0 = patch_top
    fig_w = fw - margin - fig_x0
    fig_h = patch_h + int(fh * 0.025)
    draw.rectangle([fig_x0, fig_y0, fig_x0 + fig_w, fig_y0 + fig_h],
                   outline=(70, 72, 78), width=1)
    draw.rectangle([fig_x0 + 1, fig_y0 + 1, fig_x0 + fig_w - 1, fig_y0 + int(fig_h * 0.62)],
                   fill=(206, 224, 238))
    draw.ellipse(
        [fig_x0 + int(fig_w * 0.68), fig_y0 + int(fig_h * 0.12),
         fig_x0 + int(fig_w * 0.88), fig_y0 + int(fig_h * 0.36)],
        fill=(238, 186, 62),
    )
    draw.polygon(
        [(fig_x0 + 2, fig_y0 + int(fig_h * 0.62)),
         (fig_x0 + int(fig_w * 0.30), fig_y0 + int(fig_h * 0.20)),
         (fig_x0 + int(fig_w * 0.56), fig_y0 + int(fig_h * 0.62))],
        fill=(92, 112, 86),
    )
    draw.polygon(
        [(fig_x0 + int(fig_w * 0.36), fig_y0 + int(fig_h * 0.62)),
         (fig_x0 + int(fig_w * 0.62), fig_y0 + int(fig_h * 0.30)),
         (fig_x0 + int(fig_w * 0.88), fig_y0 + int(fig_h * 0.62))],
        fill=(58, 78, 66),
    )
    draw.text(
        (fig_x0, fig_y0 + fig_h + 4), "Figure 2: simple plate", font=small,
        fill=(80, 80, 84)
    )

    footer_y = fh - int(fh * 0.045)
    draw.text((margin, footer_y), f"page {rng.randint(1, 320)}", font=small, fill=(96, 94, 90))
    draw.text((fw - margin - 90, footer_y), "synthetic set", font=small, fill=(96, 94, 90))

    rgb = np.asarray(img, dtype=np.uint8).copy()
    rgb = _add_paper_texture(rgb, np.random.default_rng(spec.seed ^ 0x51F15EED))

    text_region = (
        max(0, margin - 4),
        max(0, body_top - 6),
        min(fw, fw - margin + 4),
        min(fh, body_bottom + 6),
    )
    return FlatPage(rgb=rgb, lines=lines, text=text, text_region=text_region)


def _make_background(rng: np.random.Generator, spec: SampleSpec, w: int, h: int) -> np.ndarray:
    palettes = [
        ((74, 66, 58), (126, 112, 96)),
        ((48, 58, 64), (96, 110, 116)),
        ((92, 84, 74), (156, 142, 120)),
        ((58, 62, 54), (112, 120, 102)),
        ((70, 52, 66), (138, 112, 128)),
    ]
    dark, light = palettes[int(rng.integers(0, len(palettes)))]
    small = rng.normal(0.0, 1.0, size=(10, 8, 3)).astype(np.float32)
    low = cv2.resize(small, (w, h), interpolation=cv2.INTER_CUBIC)
    base = np.array(dark, dtype=np.float32)[None, None, :] + low * 14.0
    base = np.clip(base, 0, 255).astype(np.uint8)

    pattern = int(rng.integers(0, 4))
    if pattern == 1:
        period = int(rng.integers(24, 60))
        stripes = ((np.arange(w) // period) % 2).astype(np.float32) * 14.0
        base = np.clip(base.astype(np.float32) - stripes[None, :, None], 0, 255).astype(np.uint8)
    elif pattern == 2:
        dots = np.zeros((h, w), dtype=np.float32)
        step = int(rng.integers(28, 55))
        dots[::step, ::step] = 18.0
        dots = cv2.GaussianBlur(dots, (0, 0), 2.0)
        base = np.clip(base.astype(np.float32) + dots[..., None], 0, 255).astype(np.uint8)
    elif pattern == 3:
        xx = np.linspace(0, np.pi * 4, w, dtype=np.float32)[None, :]
        yy = np.linspace(0, np.pi * 3, h, dtype=np.float32)[:, None]
        weave = (np.sin(xx) * np.cos(yy) * 9.0)[..., None]
        base = np.clip(base.astype(np.float32) + weave, 0, 255).astype(np.uint8)

    # Clutter: books, mugs, papers, and arbitrary blocks around the page.
    for _ in range(spec.clutter):
        kind = int(rng.integers(0, 4))
        color = tuple(int(v) for v in rng.integers(24, 220, size=3))
        x0 = int(rng.integers(-w // 6, w))
        y0 = int(rng.integers(-h // 6, h))
        ww = int(rng.integers(w // 16, w // 3))
        hh = int(rng.integers(h // 24, h // 3))
        if kind == 0:
            cv2.rectangle(base, (x0, y0), (x0 + ww, y0 + hh), color, -1)
            cv2.rectangle(base, (x0, y0), (x0 + ww, y0 + hh), (24, 24, 24), 2)
        elif kind == 1:
            cv2.ellipse(base, (x0, y0), (max(8, ww // 2), max(8, hh // 2)),
                        float(rng.uniform(0, 180)), 0, 360, color, -1)
        elif kind == 2:
            pts = np.array([
                [x0, y0],
                [x0 + ww, y0 + int(rng.integers(0, hh))],
                [x0 + int(rng.integers(0, ww)), y0 + hh],
            ], dtype=np.int32)
            cv2.fillPoly(base, [pts], color)
        else:
            cv2.line(base, (x0, y0), (x0 + ww, y0 + hh), color, max(2, hh // 6))

    # Vignette and mild global colour cast.
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    nx = (xx - w / 2) / (w / 2)
    ny = (yy - h / 2) / (h / 2)
    radius = np.sqrt(nx * nx + ny * ny)
    vignette = np.clip(1.0 - spec.vignette * radius * radius, 0.55, 1.0)
    cast = np.array(
        [rng.uniform(0.96, 1.05), rng.uniform(0.96, 1.04), rng.uniform(0.94, 1.03)],
        dtype=np.float32,
    )
    out = base.astype(np.float32) * vignette[..., None] * cast[None, None, :]
    return np.clip(out, 0, 255).astype(np.uint8)


def _light_field(rng: np.random.Generator, spec: SampleSpec, w: int, h: int) -> tuple[np.ndarray, np.ndarray]:
    low = rng.normal(0.0, 1.0, size=(5, 4)).astype(np.float32)
    low = cv2.resize(low, (w, h), interpolation=cv2.INTER_CUBIC)
    low /= max(1e-6, float(np.std(low)))
    angle = rng.uniform(0.0, 2.0 * np.pi)
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    nx = xx / max(1, w - 1) - 0.5
    ny = yy / max(1, h - 1) - 0.5
    directional = np.cos(angle) * nx + np.sin(angle) * ny
    field = spec.light + 0.10 * np.clip(low, -2.0, 2.0) + 0.20 * directional
    field = np.clip(field, 0.45, 1.18)[..., None]
    warm = rng.random() < 0.55
    if warm:
        tint = np.array([1.045, 1.0, 0.93], dtype=np.float32)
    else:
        tint = np.array([0.96, 1.0, 1.035], dtype=np.float32)
    tint = tint * np.array(
        [rng.uniform(0.99, 1.01), 1.0, rng.uniform(0.98, 1.01)], dtype=np.float32
    )
    return field.astype(np.float32), tint.astype(np.float32)


def _shift_mask(mask: np.ndarray, dx: int, dy: int) -> np.ndarray:
    h, w = mask.shape[:2]
    m = np.float32([[1, 0, dx], [0, 1, dy]])
    return cv2.warpAffine(mask, m, (w, h), flags=cv2.INTER_LINEAR, borderValue=0)


def _add_soft_shadow(
    img: np.ndarray, page_alpha: np.ndarray, strength: float, rng: np.random.Generator
) -> np.ndarray:
    dx = int(rng.integers(6, 22))
    dy = int(rng.integers(8, 26))
    shadow = _shift_mask(page_alpha, dx, dy)
    shadow = cv2.GaussianBlur(shadow, (0, 0), 16.0)
    shadow = np.clip(shadow * (0.55 + 0.45 * strength), 0.0, 1.0)
    out = img.astype(np.float32) * (1.0 - 0.55 * shadow[..., None])
    return np.clip(out, 0, 255).astype(np.uint8)


def _draw_finger(
    rng: np.random.Generator,
    img: np.ndarray,
    page_mask: np.ndarray,
    w: int,
    h: int,
) -> np.ndarray:
    ys, xs = np.nonzero(page_mask > 0)
    if xs.size == 0:
        return img
    target_x = int(xs[int(rng.integers(0, xs.size))])
    target_y = int(ys[int(rng.integers(0, ys.size))])
    side = int(rng.integers(0, 3))
    if side == 0:  # left edge
        start = (-int(rng.integers(10, 50)), target_y + int(rng.integers(-80, 80)))
    elif side == 1:  # right edge
        start = (w + int(rng.integers(10, 50)), target_y + int(rng.integers(-80, 80)))
    else:  # bottom edge
        start = (target_x + int(rng.integers(-120, 120)), h + int(rng.integers(10, 50)))
    end = (int(0.55 * target_x + 0.45 * start[0]),
           int(0.55 * target_y + 0.45 * start[1]))
    end = (int(np.clip(end[0], 0, w - 1)), int(np.clip(end[1], 0, h - 1)))
    width = int(rng.integers(34, 62))
    skin = np.array(
        [rng.integers(202, 240), rng.integers(150, 190), rng.integers(118, 160)],
        dtype=np.float32,
    )

    layer = np.zeros((h, w), dtype=np.uint8)
    cv2.line(layer, start, end, 255, width, cv2.LINE_8)
    cv2.circle(layer, end, width // 2, 255, -1)
    cv2.circle(layer, start, width // 2, 255, -1)
    mask = (layer > 0).astype(np.float32)

    # Soft shadow under the finger.
    sh = _shift_mask(mask, 10, 14)
    sh = cv2.GaussianBlur(sh, (0, 0), 10.0)
    out = img.astype(np.float32) * (1.0 - 0.45 * sh[..., None])

    # Cylindrical shading: dark at the edges, a highlight down the middle.
    dist = cv2.distanceTransform(layer, cv2.DIST_L2, 5)
    dist = np.clip(dist / max(1.0, width * 0.5), 0.0, 1.0)
    shade = 0.72 + 0.38 * np.sqrt(dist)
    highlight = np.exp(-((dist - 0.62) ** 2) / 0.01) * 0.10
    color = np.clip(skin[None, None, :] * shade[..., None] + highlight[..., None] * 255.0, 0, 255)
    alpha = np.clip(mask * 0.97, 0.0, 1.0)
    alpha = cv2.GaussianBlur(alpha, (0, 0), 1.5)
    out = out * (1.0 - alpha[..., None]) + color * alpha[..., None]
    return np.clip(out, 0, 255).astype(np.uint8)


def _compose_scene(
    clean: np.ndarray,
    page_alpha: np.ndarray,
    spec: SampleSpec,
    rng: np.random.Generator,
    w: int,
    h: int,
) -> np.ndarray:
    background = _make_background(rng, spec, w, h)
    background = _add_soft_shadow(background, page_alpha, spec.shadow, rng)

    light, tint = _light_field(rng, spec, w, h)
    lit = clean.astype(np.float32) * light * tint[None, None, :]
    # A soft specular streak.
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    gx = rng.uniform(0.25, 0.75) * w
    gy = rng.uniform(0.18, 0.55) * h
    sigma = rng.uniform(0.10, 0.20) * w
    specular = np.exp(-(((xx - gx) ** 2 + (yy - gy) ** 2) / (2 * sigma * sigma))) * 0.10
    lit = lit + specular[..., None] * 255.0

    alpha = np.clip(page_alpha, 0.0, 1.0)[..., None]
    img = background.astype(np.float32) * (1.0 - alpha) + np.clip(lit, 0, 255) * alpha

    for _ in range(spec.finger_count):
        img = _draw_finger(rng, np.clip(img, 0, 255).astype(np.uint8), page_alpha > 0.1, w, h)

    if spec.blur_sigma > 0.05:
        img = cv2.GaussianBlur(img, (0, 0), float(spec.blur_sigma))
    noise = rng.normal(0.0, float(spec.noise_sigma), size=(h, w, 1))
    noise = noise + rng.normal(0.0, float(spec.noise_sigma) * 0.45, size=(h, w, 3))
    img = np.clip(img.astype(np.float32) + noise, 0, 255)
    return img.astype(np.uint8)


def _contour_gt(model: WarpModel, points: int = 9) -> tuple[dict, dict]:
    contour = model.contour(points=points)
    top_left = contour["top"][0]
    top_right = contour["top"][-1]
    bottom_left = contour["bottom"][0]
    bottom_right = contour["bottom"][-1]
    corners = {
        "top_left": top_left,
        "top_right": top_right,
        "bottom_right": bottom_right,
        "bottom_left": bottom_left,
    }
    return contour, corners


def generate_scene(spec: SampleSpec, config: Config) -> Scene:
    flat_page = render_flat_page(spec, config)
    built = build_warp(
        spec.warp,
        config.flat_width,
        config.flat_height,
        config.image_width,
        config.image_height,
        config.mesh_grid,
    )
    if built is None:
        raise RuntimeError(f"could not build a non-folding warp for sample {spec.sample_id}")
    model, mesh = built
    map_x, map_y, valid = model.invert_map()
    w, h = config.image_width, config.image_height

    clean = cv2.remap(
        flat_page.rgb, map_x, map_y, interpolation=cv2.INTER_LINEAR,
        borderMode=cv2.BORDER_CONSTANT, borderValue=(255, 255, 255),
    )
    ones = np.ones((config.flat_height, config.flat_width), dtype=np.float32)
    page_alpha = cv2.remap(
        ones, map_x, map_y, interpolation=cv2.INTER_LINEAR,
        borderMode=cv2.BORDER_CONSTANT, borderValue=0.0,
    )
    page_alpha = np.where(valid, page_alpha, 0.0).astype(np.float32)

    rng = np.random.default_rng(spec.seed ^ 0x9E3779B97F4A7C15)
    image = _compose_scene(clean, page_alpha, spec, rng, w, h)

    contour, corners = _contour_gt(model)
    gt = {
        "id": spec.sample_id,
        "tier": spec.tier,
        "seed": spec.seed,
        "image_size": [w, h],
        "flat_size": [config.flat_width, config.flat_height],
        "mesh_grid": config.mesh_grid,
        "contour": contour,
        "corners": corners,
        "text_lines": flat_page.lines,
        "text_region": list(flat_page.text_region),
        "gt_text": flat_page.text,
        "warp": {
            "bend": round(model.params.bend, 6),
            "gutter": round(model.params.gutter, 6),
            "gutter_width": round(model.params.gutter_width, 6),
            "gutter_side": model.params.gutter_side,
            "tilt_deg": round(model.params.tilt_deg, 6),
            "yaw_deg": round(model.params.yaw_deg, 6),
            "roll_deg": round(model.params.roll_deg, 6),
        },
        "effects": {
            "noise_sigma": round(spec.noise_sigma, 4),
            "blur_sigma": round(spec.blur_sigma, 4),
            "shadow": round(spec.shadow, 4),
            "light": round(spec.light, 4),
            "vignette": round(spec.vignette, 4),
            "finger_count": spec.finger_count,
            "clutter": spec.clutter,
        },
    }
    return Scene(
        image=image,
        clean_warped=clean,
        flat=flat_page.rgb,
        mesh=mesh,
        contour=contour,
        corners=corners,
        gt=gt,
        page_mask=(page_alpha > 0.05).astype(np.uint8),
        model=model,
    )
