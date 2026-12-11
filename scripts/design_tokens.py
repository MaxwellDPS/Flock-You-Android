#!/usr/bin/env python3
"""Design-token generator and drift check for Flock-You.

Single source of truth: design-system/tokens/tokens.json

Generated from it (never edit these by hand):
  app/src/main/java/com/flockyou/ui/theme/DesignTokens.kt   Kotlin constants used by the Compose theme
  app/src/main/res/values/design_tokens_colors.xml          dark colour resources not already in colors.xml
  app/src/main/res/values/colors.xml                        values of existing token colours (in place, by name)
  design-system/tokens/tokens.css                           CSS custom properties, light + dark
  design-system/preview/*.html                              self-contained preview cards for /design-sync

Usage:
  python3 scripts/design_tokens.py            regenerate everything
  python3 scripts/design_tokens.py --check    exit 1 if any generated file is stale or a contrast pair fails

Standard library only.
"""
from __future__ import annotations

import html
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DS = ROOT / "design-system"
TOKENS_JSON = DS / "tokens" / "tokens.json"
TOKENS_CSS = DS / "tokens" / "tokens.css"
BASE_CSS = DS / "src" / "base.css"
ICONS_JSON = DS / "src" / "icons.json"
CARDS_SRC = DS / "src" / "cards"
PREVIEW = DS / "preview"
KOTLIN_OUT = ROOT / "app/src/main/java/com/flockyou/ui/theme/DesignTokens.kt"
COLORS_XML = ROOT / "app/src/main/res/values/colors.xml"
GENERATED_COLORS_XML = ROOT / "app/src/main/res/values/design_tokens_colors.xml"

MODES = ("dark", "light")
NETWORK_RES = {"gen5": "5g", "gen4": "4g", "gen3": "3g", "gen2": "2g"}
VALID_GROUPS = ("Brand", "Colors", "Type", "Spacing", "Shapes", "Elevation", "Motion", "Iconography",
                "Components", "Patterns")


# --------------------------------------------------------------------------- helpers

def load_tokens() -> dict:
    return json.loads(TOKENS_JSON.read_text(encoding="utf-8"))


def flatten(node, prefix=()):
    """Yield (path tuple, leaf) for a nested dict."""
    for key, value in node.items():
        if isinstance(value, dict):
            yield from flatten(value, prefix + (key,))
        else:
            yield prefix + (key,), value


def camel(parts) -> str:
    parts = list(parts)
    return parts[0] + "".join(p[0].upper() + p[1:] for p in parts[1:])


def snake(name: str) -> str:
    return re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()


def kebab(name: str) -> str:
    return snake(name).replace("_", "-")


def color_const(path) -> str:
    """Kotlin constant name of a colour path: scheme roles are unprefixed."""
    return camel(path[1:]) if path[0] == "scheme" else camel(path)


def color_css(path) -> str:
    parts = path[1:] if path[0] == "scheme" else path
    return "--fy-" + "-".join(kebab(p) for p in parts)


def color_res(path) -> str:
    """Android resource name for a DARK colour path (light colours are Kotlin-only)."""
    if path[0] == "scheme":
        return "md_theme_dark_" + path[1]
    if path[0] == "threat":
        return "threat_" + path[1] + ("" if path[2] == "accent" else "_" + snake(path[2]))
    if path[0] == "network":
        return "network_" + NETWORK_RES[path[1]]
    return "_".join(snake(p) for p in path)


def rgb(hex_color: str):
    h = hex_color.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def luminance(hex_color: str) -> float:
    def lin(c):
        c /= 255
        return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4
    r, g, b = (lin(c) for c in rgb(hex_color))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a: str, b: str) -> float:
    la, lb = luminance(a), luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def blend(fg: str, bg: str, alpha: float) -> str:
    f, b = rgb(fg), rgb(bg)
    return "#" + "".join("%02X" % round(f[i] * alpha + b[i] * (1 - alpha)) for i in range(3))


def lookup(colors: dict, path: str) -> str:
    node = colors
    for part in path.split("."):
        node = node[part]
    return node


def expand_pairs(tokens: dict, mode: str):
    """Expand the contrast pair list (with * wildcards and tint: backgrounds) to concrete rows."""
    colors = tokens["color"][mode]
    tint = tokens["opacity"]["tint"]
    for pair in tokens["contrast"]["pairs"]:
        fg_spec, bg_spec, minimum = pair["fg"], pair["bg"], pair["min"]
        if "*" in fg_spec or "*" in bg_spec:
            family = (fg_spec if "*" in fg_spec else bg_spec.split(":")[-1].split("@")[0]).split(".")[0]
            keys = list(colors[family].keys())
        else:
            keys = [None]
        for key in keys:
            fg_path = fg_spec.replace("*", key) if key else fg_spec
            bg_path = bg_spec.replace("*", key) if key else bg_spec
            fg = lookup(colors, fg_path)
            if bg_path.startswith("tint:"):
                tinted, surface = bg_path[5:].split("@")
                bg = blend(lookup(colors, tinted), lookup(colors, surface), tint)
            else:
                bg = lookup(colors, bg_path)
            yield fg_path, bg_path, fg, bg, minimum, contrast(fg, bg)


def contrast_failures(tokens: dict):
    out = []
    for mode in MODES:
        for fg_path, bg_path, fg, bg, minimum, ratio in expand_pairs(tokens, mode):
            if ratio < minimum:
                out.append(f"{mode}: {fg_path} ({fg}) on {bg_path} ({bg}) = {ratio:.2f}, needs {minimum}")
    return out


# --------------------------------------------------------------------------- Kotlin

def kotlin_number(value) -> str:
    return f"{float(value)}f"


def gen_kotlin(tokens: dict) -> str:
    out = [
        "// GENERATED FILE - DO NOT EDIT.",
        "// Source: design-system/tokens/tokens.json",
        "// Regenerate: python3 scripts/design_tokens.py   (DesignTokensParityTest fails when this file is stale)",
        "package com.flockyou.ui.theme",
        "",
        "/**",
        " * Raw design-token values (ARGB longs, dp/sp/ms numbers). Compose code does not read these directly:",
        " * use [FlockTheme] (colors, spacing, shapes, elevation, motion, sizes) and MaterialTheme instead.",
        " */",
        "@Suppress(\"MagicNumber\")",
        "object DesignTokens {",
    ]
    for mode in MODES:
        out.append(f"    object {mode.capitalize()}Colors {{")
        for path, value in flatten(tokens["color"][mode]):
            out.append(f"        const val {color_const(path)}: Long = 0xFF{value.lstrip('#').upper()}")
        out.append("    }")
        out.append("")
    for group in ("spacing", "radius", "elevation", "size", "motion"):
        out.append(f"    object {group.capitalize()} {{")
        for key, value in tokens[group].items():
            out.append(f"        const val {key}: Int = {int(value)}")
        out.append("    }")
        out.append("")
    out.append("    object Opacity {")
    for key, value in tokens["opacity"].items():
        out.append(f"        const val {key}: Float = {kotlin_number(value)}")
    out.append("    }")
    out.append("")
    out.append("    object Type {")
    for name, spec in tokens["typography"].items():
        out.append(f"        const val {name}Size: Float = {kotlin_number(spec['size'])}")
        out.append(f"        const val {name}LineHeight: Float = {kotlin_number(spec['lineHeight'])}")
        out.append(f"        const val {name}Weight: Int = {int(spec['weight'])}")
        out.append(f"        const val {name}Tracking: Float = {kotlin_number(spec['tracking'])}")
        out.append(f"        const val {name}Mono: Boolean = {'true' if spec['family'] == 'mono' else 'false'}")
    out.append("    }")
    out.append("}")
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- Android colour resources

COLOR_LINE = re.compile(r'(<color name="([A-Za-z0-9_]+)">)(#[0-9A-Fa-f]{6,8})(</color>)')


def gen_android_colors(tokens: dict, colors_xml: str):
    """Return (updated colors.xml text, generated xml text)."""
    wanted = {color_res(path): value.upper() for path, value in flatten(tokens["color"]["dark"])}
    existing = {m.group(2) for m in COLOR_LINE.finditer(colors_xml)}

    def repl(match):
        name = match.group(2)
        if name in wanted:
            return match.group(1) + wanted[name] + match.group(4)
        return match.group(0)

    updated = COLOR_LINE.sub(repl, colors_xml)
    extra = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<!-- GENERATED FILE - DO NOT EDIT. Source: design-system/tokens/tokens.json -->",
        "<!-- Regenerate: python3 scripts/design_tokens.py -->",
        "<!-- Dark-theme design-token colours that are not declared in colors.xml. OEM builds may override them. -->",
        "<resources>",
    ]
    for name, value in wanted.items():
        if name not in existing:
            extra.append(f'    <color name="{name}">{value}</color>')
    extra.append("</resources>")
    return updated, "\n".join(extra) + "\n"


# --------------------------------------------------------------------------- CSS

def css_color_block(tokens: dict, mode: str, indent="  ") -> str:
    lines = []
    for path, value in flatten(tokens["color"][mode]):
        lines.append(f"{indent}{color_css(path)}: {value.upper()};")
    lines.append(f"{indent}--fy-shadow-color: {'0 0 0' if mode == 'dark' else '31 41 55'};")
    lines.append(f"{indent}color-scheme: {mode};")
    return "\n".join(lines)


def css_shadow(dp: int) -> str:
    if dp == 0:
        return "none"
    return (f"0 {max(1, round(dp * 0.5))}px {dp * 2}px rgb(var(--fy-shadow-color) / 0.30), "
            f"0 {max(1, round(dp * 0.25))}px {max(1, dp)}px rgb(var(--fy-shadow-color) / 0.22)")


# Fallbacks after the bundled family: the HTML previews have no bundled font files, so they fall back to the
# system UI / monospace faces. No web-font import, ever.
FONT_FALLBACKS = {
    "default": 'system-ui, -apple-system, "Segoe UI", sans-serif',
    "mono": 'ui-monospace, "SF Mono", Menlo, Consolas, monospace',
}


def font_stack(tokens: dict, key: str) -> str:
    return f'"{tokens["fonts"][key]}", {FONT_FALLBACKS[key]}'


def gen_css(tokens: dict) -> str:
    out = [
        "/* GENERATED FILE - DO NOT EDIT. Source: design-system/tokens/tokens.json */",
        "/* Regenerate: python3 scripts/design_tokens.py */",
        "/* 1dp = 1px, 1sp = 1px. Colours default to the dark theme (the app's shipping theme). */",
        ":root {",
    ]
    for key, value in tokens["spacing"].items():
        out.append(f"  --fy-space-{kebab(key)}: {value}px;")
    for key, value in tokens["radius"].items():
        out.append(f"  --fy-radius-{kebab(key)}: {value}px;")
    for key, value in tokens["elevation"].items():
        out.append(f"  --fy-elevation-{kebab(key)}: {css_shadow(value)};")
    for key, value in tokens["size"].items():
        out.append(f"  --fy-size-{kebab(key)}: {value}px;")
    for key, value in tokens["motion"].items():
        out.append(f"  --fy-motion-{kebab(key)}: {value}ms;")
    for key, value in tokens["opacity"].items():
        out.append(f"  --fy-opacity-{kebab(key)}: {value};")
    out.append(f'  --fy-font-default: {font_stack(tokens, "default")};')
    out.append(f'  --fy-font-mono: {font_stack(tokens, "mono")};')
    out.append("}")
    out.append(":root, .theme-dark {")
    out.append(css_color_block(tokens, "dark"))
    out.append("}")
    out.append(".theme-light {")
    out.append(css_color_block(tokens, "light"))
    out.append("}")
    out.append("@media (prefers-color-scheme: light) {")
    out.append("  :root:not(.theme-dark) {")
    out.append(css_color_block(tokens, "light", indent="    "))
    out.append("  }")
    out.append("}")
    for name, spec in tokens["typography"].items():
        family = "var(--fy-font-mono)" if spec["family"] == "mono" else "var(--fy-font-default)"
        out.append(
            f".t-{kebab(name)} {{ font-family: {family}; font-size: {spec['size']}px; "
            f"line-height: {spec['lineHeight']}px; font-weight: {spec['weight']}; "
            f"letter-spacing: {spec['tracking']}px; }}"
        )
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- preview cards

def esc(text) -> str:
    return html.escape(str(text), quote=True)


def icon_svg(icons: dict, name: str, cls: str = "") -> str:
    if name not in icons:
        raise SystemExit(f"design_tokens: unknown icon '{name}' (add it to design-system/src/icons.json)")
    body = icons[name]["svg"]
    klass = "ic" + (" " + cls if cls else "")
    return f'<svg class="{klass}" viewBox="0 0 24 24" aria-hidden="true" focusable="false">{body}</svg>'


ICON_REF = re.compile(r"\{\{icon:([a-z0-9_]+)(?:\s+([a-z0-9 _-]+))?\}\}")


def expand_icons(fragment: str, icons: dict) -> str:
    return ICON_REF.sub(lambda m: icon_svg(icons, m.group(1), m.group(2) or ""), fragment)


def swatch(label: str, value: str, on: str, note: str = "") -> str:
    ratio = contrast(on, value)
    return (f'<div class="sw"><div class="sw-chip" style="background:{value};color:{on}">Aa</div>'
            f'<div class="sw-meta"><div class="sw-name">{esc(label)}</div>'
            f'<div class="sw-hex">{value.upper()}</div>'
            f'<div class="sw-note">{esc(note) if note else f"text {ratio:.1f}:1"}</div></div></div>')


def best_on(colors: dict, value: str) -> str:
    a, b = colors["scheme"]["onSurface"], colors["scheme"]["surface"]
    return a if contrast(a, value) >= contrast(b, value) else b


def card_color_roles(tokens, mode, icons):
    c = tokens["color"][mode]
    s = c["scheme"]
    groups = [
        ("Primary - scanning, positive action", ["primary", "onPrimary", "primaryContainer", "onPrimaryContainer"]),
        ("Secondary - caution", ["secondary", "onSecondary", "secondaryContainer", "onSecondaryContainer"]),
        ("Tertiary - information", ["tertiary", "onTertiary", "tertiaryContainer", "onTertiaryContainer"]),
        ("Error - destructive, failure", ["error", "onError", "errorContainer", "onErrorContainer"]),
        ("Surfaces", ["background", "surface", "surfaceVariant", "inverseSurface"]),
        ("Content and lines", ["onSurface", "onSurfaceVariant", "outline", "outlineVariant"]),
    ]
    partner = {"background": "onBackground", "surface": "onSurface", "surfaceVariant": "onSurfaceVariant",
               "inverseSurface": "inverseOnSurface", "onSurface": "surface", "onSurfaceVariant": "surface",
               "outline": "surface", "outlineVariant": "surface"}
    out = []
    for title, names in groups:
        out.append(f'<h3 class="ds-sub">{esc(title)}</h3><div class="sw-grid">')
        for name in names:
            if name in partner:
                on = s[partner[name]]
            elif name.startswith("on"):
                on = s[name[2].lower() + name[3:]]
            else:
                on = s["on" + name[0].upper() + name[1:]]
            out.append(swatch(name, s[name], on))
        out.append("</div>")
    return "".join(out)


THREAT_ICON = {"critical": "dangerous", "high": "warning", "medium": "error", "low": "info", "info": "info_outline"}
THREAT_LABEL = {"critical": "CRITICAL", "high": "HIGH", "medium": "MEDIUM", "low": "LOW", "info": "INFO"}
THREAT_RANGE = {"critical": "90-100", "high": "70-89", "medium": "50-69", "low": "30-49", "info": "0-29"}


def card_color_threat(tokens, mode, icons):
    c = tokens["color"][mode]
    surface = c["scheme"]["surface"]
    rows = ['<p class="ds-note">Severity is never colour alone: every level pairs its colour with a distinct '
            'glyph and a text label. <b>accent</b> is for stripes, icons and graphics (3:1), <b>text</b> for '
            'coloured text on surfaces (4.5:1), <b>container / onContainer</b> for badges (4.5:1).</p>',
            '<table class="tok"><thead><tr><th>Level</th><th>Score</th><th>Badge</th><th>accent</th><th>text</th>'
            '<th>container</th><th>onContainer</th></tr></thead><tbody>']
    for key, t in c["threat"].items():
        badge = (f'<span class="badge" style="background:{t["container"]};color:{t["onContainer"]}">'
                 f'{icon_svg(icons, THREAT_ICON[key])}{THREAT_LABEL[key]}</span>')

        def cell(value, against, need):
            ratio = contrast(value, against)
            return (f'<td><span class="dot" style="background:{value}"></span><code>{value.upper()}</code>'
                    f'<small>{ratio:.1f}:1 (min {need})</small></td>')
        rows.append(
            f'<tr><th scope="row">{THREAT_LABEL[key]}</th><td>{THREAT_RANGE[key]}</td><td>{badge}</td>'
            + cell(t["accent"], surface, 3) + cell(t["text"], surface, 4.5)
            + f'<td><span class="dot" style="background:{t["container"]}"></span><code>{t["container"].upper()}</code></td>'
            + cell(t["onContainer"], t["container"], 4.5) + "</tr>")
    rows.append("</tbody></table>")
    return "".join(rows)


PROTOCOL_META = {
    "wifi": ("Wi-Fi", "wifi"), "bluetoothLe": ("Bluetooth LE", "bluetooth"), "cellular": ("Cellular", "cell_tower"),
    "satellite": ("Satellite", "satellite"), "gnss": ("GNSS", "gps"), "audio": ("Ultrasonic", "hearing"),
    "rf": ("RF", "antenna"),
}


def chip(label, color, surface, tint, icons, icon=None):
    bg = blend(color, surface, tint)
    glyph = icon_svg(icons, icon) if icon else '<span class="chip-dot"></span>'
    return f'<span class="chip" style="background:{bg};color:{color}">{glyph}{esc(label)}</span>'


def card_color_protocol(tokens, mode, icons):
    c = tokens["color"][mode]
    surface, tint = c["scheme"]["surface"], tokens["opacity"]["tint"]
    out = ['<p class="ds-note">One hue per detection protocol, used for protocol chips, filter chips and chart '
           'series. Always shown with the protocol icon and name.</p><div class="sw-grid">']
    for key, value in c["protocol"].items():
        label, icon = PROTOCOL_META[key]
        out.append(f'<div class="sw"><div class="sw-chip" style="background:{surface};color:{value};'
                   f'border:1px solid var(--fy-outline-variant)">{icon_svg(icons, icon)}</div>'
                   f'<div class="sw-meta"><div class="sw-name">{esc(label)}</div><div class="sw-hex">{value.upper()}</div>'
                   f'<div class="sw-note">{contrast(value, surface):.1f}:1 on surface</div></div></div>')
    out.append('</div><h3 class="ds-sub">As chips (colour at opacity.tint over surface)</h3><div class="row wrap">')
    for key, value in c["protocol"].items():
        label, icon = PROTOCOL_META[key]
        out.append(chip(label, value, surface, tint, icons, icon))
    out.append("</div>")
    return "".join(out)


FAMILY_LABELS = {
    "status": {"active": "Active", "error": "Error", "warning": "Warning", "disabled": "Disabled", "inactive": "Inactive"},
    "signal": {"excellent": "Excellent", "good": "Good", "medium": "Medium", "weak": "Weak", "veryWeak": "Very weak", "unknown": "Unknown"},
    "network": {"gen5": "5G", "gen4": "4G / LTE", "gen3": "3G", "gen2": "2G"},
}
FAMILY_TITLES = {"status": "Subsystem status", "signal": "Signal strength", "network": "Network generation"}


def card_color_status(tokens, mode, icons):
    c = tokens["color"][mode]
    surface, tint = c["scheme"]["surface"], tokens["opacity"]["tint"]
    out = []
    for family in ("status", "signal", "network"):
        out.append(f'<h3 class="ds-sub">{FAMILY_TITLES[family]}</h3><div class="sw-grid">')
        for key, value in c[family].items():
            out.append(swatch(FAMILY_LABELS[family][key], value, best_on(c, value),
                              f"{contrast(value, surface):.1f}:1 on surface"))
        out.append('</div><div class="row wrap">')
        for key, value in c[family].items():
            out.append(chip(FAMILY_LABELS[family][key], value, surface, tint, icons))
        out.append("</div>")
    return "".join(out)


def card_contrast(tokens, mode, icons):
    rows = ['<p class="ds-note">Every pair below is asserted by <code>DesignTokensContrastTest</code> and '
            '<code>scripts/design_tokens.py --check</code>.</p>',
            '<table class="tok compact"><thead><tr><th>Foreground</th><th>Background</th><th>Sample</th>'
            '<th>Ratio</th><th>Min</th></tr></thead><tbody>']
    for fg_path, bg_path, fg, bg, minimum, ratio in expand_pairs(tokens, mode):
        ok = "pass" if ratio >= minimum else "FAIL"
        rows.append(f'<tr><td><code>{esc(fg_path)}</code></td><td><code>{esc(bg_path)}</code></td>'
                    f'<td><span class="sample" style="background:{bg};color:{fg}">Aa 123</span></td>'
                    f'<td>{ratio:.2f}</td><td>{minimum} {ok}</td></tr>')
    rows.append("</tbody></table>")
    return "".join(rows)


TYPE_USE = {
    "displayLarge": "Hero numerals", "displayMedium": "Threat score", "displaySmall": "Large counters",
    "headlineLarge": "Full-screen alerts", "headlineMedium": "Onboarding titles", "headlineSmall": "Dialog titles",
    "titleLarge": "Top app bar", "titleMedium": "Card titles", "titleSmall": "Row titles, device names",
    "bodyLarge": "Long-form copy", "bodyMedium": "Default body", "bodySmall": "Supporting text",
    "labelLarge": "Buttons", "labelMedium": "Section headers, chips", "labelSmall": "Badges, metadata",
    "dataMedium": "MAC, SSID, cell IDs", "dataSmall": "Dense technical values",
}


def card_type(tokens, mode, icons):
    fonts = tokens["fonts"]
    out = [f'<p class="ds-note">{esc(fonts["default"])} for UI text, {esc(fonts["mono"])} for data styles; both are '
           f'bundled with the app ({esc(fonts["license"])}). Sizes are sp and follow the system font scale; never '
           'set fixed heights on text containers.</p><div class="type-list">']
    for name, spec in tokens["typography"].items():
        sample = "A4:CF:12:8B:01:7E  -67 dBm" if spec["family"] == "mono" else "Watch the watchers"
        out.append(f'<div class="type-row"><div class="type-meta"><code>{name}</code>'
                   f'<small>{spec["size"]}/{spec["lineHeight"]} sp, {spec["weight"]}'
                   f'{", mono" if spec["family"] == "mono" else ""}</small><small>{esc(TYPE_USE.get(name, ""))}</small></div>'
                   f'<div class="type-sample t-{kebab(name)}">{sample}</div></div>')
    out.append("</div>")
    return "".join(out)


SPACING_USE = {"none": "-", "xxs": "icon to label in dense metadata", "xs": "inside chips, between stacked labels",
    "sm": "between related elements", "md": "card inner padding (dense), list gaps",
    "lg": "screen edge, card padding, row padding", "xl": "between sections", "xxl": "empty-state padding",
    "xxxl": "hero spacing"}


def card_spacing(tokens, mode, icons):
    out = ['<table class="tok"><thead><tr><th>Token</th><th>dp</th><th></th><th>Use</th></tr></thead><tbody>']
    for key, value in tokens["spacing"].items():
        out.append(f'<tr><td><code>spacing.{key}</code></td><td>{value}</td>'
                   f'<td><span class="bar" style="width:{max(value, 1)}px"></span></td><td>{esc(SPACING_USE.get(key, ""))}</td></tr>')
    out.append('</tbody></table><h3 class="ds-sub">Sizes</h3><table class="tok"><thead><tr><th>Token</th><th>dp</th>'
               '<th></th></tr></thead><tbody>')
    for key, value in tokens["size"].items():
        out.append(f'<tr><td><code>size.{key}</code></td><td>{value}</td>'
                   f'<td><span class="bar" style="width:{value}px"></span></td></tr>')
    out.append("</tbody></table>")
    return "".join(out)


RADIUS_USE = {"none": "full-bleed", "xs": "badges, inline tags, progress", "sm": "chips, small buttons, insets",
    "md": "cards, icon tiles, text fields", "lg": "hero cards, banners", "xl": "sheets, dialogs",
    "full": "pills, dots, FAB"}


def card_shapes(tokens, mode, icons):
    out = ['<div class="shape-grid">']
    for key, value in tokens["radius"].items():
        out.append(f'<div class="shape"><div class="shape-box" style="border-radius:{min(value, 40)}px"></div>'
                   f'<code>radius.{key}</code><small>{value if value < 999 else "50%"}'
                   f'{" dp" if value < 999 else ""} - {esc(RADIUS_USE.get(key, ""))}</small></div>')
    out.append("</div>")
    return "".join(out)


ELEVATION_USE = {"level0": "flat lists, cards on background", "level1": "cards, badges for high severity",
    "level2": "raised cards, app bars on scroll", "level3": "dialogs, menus, FAB", "level4": "active threat header"}


def card_elevation(tokens, mode, icons):
    out = ['<p class="ds-note">The dark theme leans on surface colour steps (background, surface, surfaceVariant); '
           'shadows are a secondary cue.</p><div class="shape-grid">']
    for key, value in tokens["elevation"].items():
        out.append(f'<div class="shape"><div class="elev-box" style="box-shadow:var(--fy-elevation-{kebab(key)})"></div>'
                   f'<code>elevation.{key}</code><small>{value} dp - {esc(ELEVATION_USE.get(key, ""))}</small></div>')
    out.append("</div>")
    return "".join(out)


MOTION_USE = {"fast": "state layers, chip selection, icon swaps", "standard": "expand / collapse, fades",
    "emphasized": "sheets, screen transitions", "pulse": "active-threat pulse (half cycle)",
    "sweep": "radar sweep (one revolution)"}


def card_motion(tokens, mode, icons):
    out = ['<p class="ds-note">Animations are decorative only; state is always readable without them. The cards '
           'honour <code>prefers-reduced-motion</code>.</p><table class="tok"><thead><tr><th>Token</th><th>ms</th>'
           '<th></th><th>Use</th></tr></thead><tbody>']
    for key, value in tokens["motion"].items():
        out.append(f'<tr><td><code>motion.{key}</code></td><td>{value}</td><td><span class="motion-track">'
                   f'<span class="motion-dot" style="animation-duration:{value * 2}ms"></span></span></td>'
                   f'<td>{esc(MOTION_USE.get(key, ""))}</td></tr>')
    out.append("</tbody></table>")
    return "".join(out)


def card_icons(tokens, mode, icons):
    out = ['<p class="ds-note">The app uses Material Icons (filled) from <code>material-icons-extended</code>. '
           'These inline glyphs are stand-ins for the cards; the Kotlin name under each is the icon the app uses.</p>'
           '<div class="icon-grid">']
    for name, spec in icons.items():
        out.append(f'<div class="icon-cell">{icon_svg(icons, name, "lg")}<code>{esc(spec.get("material", name))}</code>'
                   f'<small>{esc(spec.get("use", ""))}</small></div>')
    out.append('</div><h3 class="ds-sub">Sizes</h3><div class="row">')
    for key in ("iconXs", "iconSm", "iconMd", "iconLg"):
        size = tokens["size"][key]
        out.append(f'<span class="icon-size"><svg class="ic" style="width:{size}px;height:{size}px" viewBox="0 0 24 24">'
                   f'{icons["shield"]["svg"]}</svg><small>{key} {size}dp</small></span>')
    out.append("</div>")
    return "".join(out)


TOKEN_CARDS = [
    # (file, group, title, description, renderer)
    ("colors-roles", "Colors", "Colour roles", "Material 3 colour scheme roles used by MaterialTheme.colorScheme.", card_color_roles),
    ("colors-threat-scale", "Colors", "Threat severity scale", "FlockTheme.colors.threat(level): CRITICAL, HIGH, MEDIUM, LOW, INFO.", card_color_threat),
    ("colors-protocols", "Colors", "Protocol colours", "FlockTheme.colors.protocol(protocol): one hue per detection protocol.", card_color_protocol),
    ("colors-status-signal", "Colors", "Status, signal and network colours", "FlockTheme.colors status / signal / network families.", card_color_status),
    ("colors-contrast", "Colors", "Contrast matrix", "WCAG AA pairs checked numerically in CI.", card_contrast),
    ("type-scale", "Type", "Type scale", "MaterialTheme.typography plus FlockTheme.typography.dataMedium / dataSmall.", card_type),
    ("spacing-scale", "Spacing", "Spacing and sizes", "FlockTheme.spacing and FlockTheme.sizes.", card_spacing),
    ("shapes", "Shapes", "Shape scale", "FlockTheme.shapes (also wired into MaterialTheme.shapes).", card_shapes),
    ("elevation", "Elevation", "Elevation", "FlockTheme.elevation.", card_elevation),
    ("motion", "Motion", "Motion durations", "FlockTheme.motion.", card_motion),
    ("iconography", "Iconography", "Iconography", "Severity, protocol and action glyphs.", card_icons),
]

FRONT_MATTER = re.compile(r"\A<!--\s*card\s*\n(.*?)\n-->\s*\n", re.S)


def parse_fragment(path: Path):
    text = path.read_text(encoding="utf-8")
    match = FRONT_MATTER.match(text)
    if not match:
        raise SystemExit(f"design_tokens: {path} must start with a '<!-- card' front-matter block")
    meta = {}
    for line in match.group(1).splitlines():
        if ":" in line:
            key, value = line.split(":", 1)
            meta[key.strip()] = value.strip()
    for required in ("group", "title", "description"):
        if required not in meta:
            raise SystemExit(f"design_tokens: {path} front matter lacks '{required}'")
    return meta, text[match.end():]


def render_card(group, title, description, body_dark, body_light, css, source_note) -> str:
    if group not in VALID_GROUPS:
        raise SystemExit(f"design_tokens: unknown card group '{group}'")
    return f"""<!-- @dsCard group="{esc(group)}" -->
<!DOCTYPE html>
<!-- GENERATED FILE - DO NOT EDIT. {source_note} Regenerate: python3 scripts/design_tokens.py -->
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{esc(title)} - Flock-You design system</title>
<style>
{css}</style>
</head>
<body>
<header class="ds-head">
<p class="ds-group">{esc(group)}</p>
<h1>{esc(title)}</h1>
<p class="ds-desc">{esc(description)}</p>
</header>
<main class="ds-pair">
<section class="ds-panel theme-dark" aria-label="Dark theme">
<h2 class="ds-mode">Dark (shipping theme)</h2>
{body_dark}
</section>
<section class="ds-panel theme-light" aria-label="Light theme">
<h2 class="ds-mode">Light</h2>
{body_light}
</section>
</main>
</body>
</html>
"""


def gen_cards(tokens: dict, css_tokens: str) -> dict:
    """Return {preview path: content}."""
    icons = json.loads(ICONS_JSON.read_text(encoding="utf-8"))
    css = css_tokens + BASE_CSS.read_text(encoding="utf-8")
    out = {}
    for name, group, title, description, renderer in TOKEN_CARDS:
        out[PREVIEW / f"{name}.html"] = render_card(
            group, title, description, renderer(tokens, "dark", icons), renderer(tokens, "light", icons), css,
            "Source: design-system/tokens/tokens.json.")
    for path in sorted(CARDS_SRC.glob("*.html")):
        meta, fragment = parse_fragment(path)
        body = expand_icons(fragment, icons)
        target = PREVIEW / path.name
        if target in out:
            raise SystemExit(f"design_tokens: {path.name} collides with a generated token card")
        out[target] = render_card(meta["group"], meta["title"], meta["description"], body, body, css,
                                  f"Source: design-system/src/cards/{path.name}.")
    return out


# --------------------------------------------------------------------------- source lint

LITERAL_COLOR = re.compile(r"(?<![&\w])#[0-9a-fA-F]{3,8}\b|\b(?:rgb|hsl)a?\(")


def source_lint():
    """Hand-written card sources may only use token custom properties, never literal colours."""
    problems = []
    for path in [BASE_CSS, *sorted(CARDS_SRC.glob("*.html"))]:
        for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if LITERAL_COLOR.search(line):
                problems.append(f"{path.relative_to(ROOT)}:{number}: literal colour, use a --fy-* token")
    return problems


# --------------------------------------------------------------------------- driver

def build_outputs(tokens: dict) -> dict:
    css = gen_css(tokens)
    colors_xml, generated_xml = gen_android_colors(tokens, COLORS_XML.read_text(encoding="utf-8"))
    outputs = {
        KOTLIN_OUT: gen_kotlin(tokens),
        COLORS_XML: colors_xml,
        GENERATED_COLORS_XML: generated_xml,
        TOKENS_CSS: css,
    }
    outputs.update(gen_cards(tokens, css))
    return outputs


def main(argv) -> int:
    args = list(argv)
    if "-h" in args or "--help" in args:
        print(__doc__)
        return 0
    unknown = [a for a in args if a != "--check"]
    if unknown:
        # Never regenerate on a mistyped option: writing files is the default action.
        print("unknown argument: " + " ".join(unknown) + " (see --help)", file=sys.stderr)
        return 2
    check = "--check" in args
    tokens = load_tokens()
    problems = ["CONTRAST FAIL " + p for p in contrast_failures(tokens)]
    problems += ["LINT " + p for p in source_lint()]
    for problem in problems:
        print(problem)
    outputs = build_outputs(tokens)

    stale = []
    for path, content in outputs.items():
        current = path.read_text(encoding="utf-8") if path.exists() else None
        if current != content:
            stale.append(path)
            if not check:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content, encoding="utf-8")
    orphans = [p for p in sorted(PREVIEW.glob("*.html")) if p not in outputs]
    for orphan in orphans:
        if not check:
            orphan.unlink()

    rel = lambda p: str(p.relative_to(ROOT))
    if check:
        for path in stale:
            print("STALE " + rel(path))
        for orphan in orphans:
            print("ORPHAN " + rel(orphan) + " (no source card)")
        if stale or orphans or problems:
            print("design tokens are out of sync: run python3 scripts/design_tokens.py and commit the result")
            return 1
        print(f"design tokens in sync ({len(outputs)} generated files, "
              f"{sum(1 for m in MODES for _ in expand_pairs(tokens, m))} contrast pairs)")
        return 0
    for path in stale:
        print("wrote " + rel(path))
    for orphan in orphans:
        print("removed " + rel(orphan))
    if not stale and not orphans:
        print("nothing to do: generated files already match tokens.json")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
