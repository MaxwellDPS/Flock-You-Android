#!/usr/bin/env python3
"""Build the file tree of the Flock You "Design System" page on claude.ai from the code.

Inputs (all in this repository):
  design-system/tokens/tokens.json          the tokens (single source of truth)
  design-system/src/base.css                component CSS of the preview cards
  design-system/src/icons.json              inline icon stand-ins
  design-system/src/cards/*.html            component and pattern card bodies
  design-system/src/artifact/README.md      the brand book shown on the page
  design-system/src/artifact/cover.html     the cover shown above it
  design-system/ADOPTION.md                 published as a further section

Output: <out>/project/... in the layout the Design System artifact type reads:
  tokens.json            tokens as LISTS ({"tokens": [{"name", "value", "usage"}]}), dark theme first
  tokens.css             the same tokens as CSS custom properties (--<name>), one block per theme
  README.md, ADOPTION.md the brand book and one further section
  components/bundle.css  base.css, loaded into every preview after tokens.css
  components/<Name>/README.md + preview.html   one per card in src/cards, plus Iconography
  components/Cover/preview.html                the cover (no README beside it, by the type's rule)
  design-system.json     the index; it is published LAST

Usage:
  python3 scripts/design_system_artifact.py --out <dir> [--by NAME] [--at ISO] [--created-at ISO] [--ref REF]

The tree is not committed: it is rebuilt from the sources above whenever it is published.
Standard library only. Nothing is uploaded by this script.
"""
from __future__ import annotations

import argparse
import datetime
import json
import re
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import design_tokens as dt  # noqa: E402

SYSTEM_NAME = "Flock You"
NAMESPACE = "FlockYou"
ARTIFACT_SRC = dt.DS / "src" / "artifact"
THEMES = [{"id": "dark", "name": "Dark"}, {"id": "light", "name": "Light"}]  # primary (shipping) theme first

NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
HEX_RE = re.compile(r"^#[0-9a-f]{6}$")
COMPONENT_RE = re.compile(r"^[A-Za-z_$][A-Za-z0-9_$]*$")
FORBIDDEN_TAGS = re.compile(r"<\s*(iframe|frame|object|embed|portal|noscript)\b", re.I)
# The app bundles IBM Plex Sans (UI text) and IBM Plex Mono (data styles) under the SIL OFL 1.1: each stack
# must lead with its family, followed only by system fallbacks. Any other family (the platform stacks the app
# used before, a web font) is refused.
FONT_FAMILIES = {"default": "IBM Plex Sans", "mono": "IBM Plex Mono"}
FONT_FALLBACKS = {"system-ui", "-apple-system", "Segoe UI", "sans-serif", "ui-monospace", "SF Mono", "Menlo",
                  "Consolas", "monospace"}

# Cards built from design-system/src/cards (enumerated by glob) that the page must always carry: the screen
# patterns of the reworked app and the shared sensor and settings components. A missing one fails the build
# instead of silently dropping a screen from the page. Settings / Protection: Phase 4 (pattern-settings.html,
# pattern-protection.html, component-settings-rows-v2.html). Onboarding / Alert / Lock: Phase 5
# (pattern-onboarding.html, pattern-alert.html, pattern-lock.html).
REQUIRED_COMPONENTS = ("Home", "Nearby", "DetectionDetail", "Sensor", "SensorAnomalyCard", "CellTimeline",
                       "SensorTile", "ExpandableSection", "RawFields", "Settings", "Protection", "SettingsRowsV2",
                       "Onboarding", "Alert", "Lock")

SURFACES = "`fy-surface`, `fy-surface-variant` and `fy-background`"

SCHEME_USAGE = {
    "primary": "Brand and scanning colour: filled buttons, switches that are on, slider fill, section headers. "
               "As text it reads on `fy-surface` and `fy-background`.",
    "onPrimary": "Text and icons on `fy-primary`.",
    "primaryContainer": "Quieter brand fill: FAB, count pills.",
    "onPrimaryContainer": "Text and icons on `fy-primary-container`.",
    "secondary": "Caution accent. As text it reads on `fy-surface`.",
    "onSecondary": "Text and icons on `fy-secondary`.",
    "secondaryContainer": "Selected filter chips and tonal buttons.",
    "onSecondaryContainer": "Text and icons on `fy-secondary-container`.",
    "tertiary": "Informational accent. As text it reads on `fy-surface`.",
    "onTertiary": "Text and icons on `fy-tertiary`.",
    "tertiaryContainer": "Informational fills.",
    "onTertiaryContainer": "Text and icons on `fy-tertiary-container`.",
    "error": "Destructive actions and failures: danger buttons, error-state icon. As text it reads on `fy-surface`. "
             "Never used for severity.",
    "onError": "Text and icons on `fy-error`.",
    "errorContainer": "Fill behind longer error copy.",
    "onErrorContainer": "Text and icons on `fy-error-container`.",
    "background": "Screen background, the lowest surface.",
    "onBackground": "Text on `fy-background`.",
    "surface": "Cards, sheets, dialogs and settings groups.",
    "onSurface": "Primary text on `fy-surface` and `fy-surface-variant`, and on every `fy-threat-*-container`.",
    "surfaceVariant": "Insets, switch and slider tracks, skeletons, secondary cards.",
    "onSurfaceVariant": f"Secondary text, metadata and inactive icons on {SURFACES}.",
    "outline": "Control borders (outlined buttons, filter chips, a switch that is off) on `fy-surface` and "
               "`fy-background`: 3:1, not for text.",
    "outlineVariant": "Hairline dividers and card borders. Decorative: below 3:1 by design, never the only cue.",
    "inverseSurface": "Snackbar background.",
    "inverseOnSurface": "Text on `fy-inverse-surface`.",
    "inversePrimary": "Action label on `fy-inverse-surface`.",
    "surfaceTint": "Material 3 tonal-elevation tint, the same value as `fy-primary`. Not used directly.",
}

THREAT_USAGE = {
    "accent": "{label} severity (score {range}): stripes, icons and chart marks on " + SURFACES
              + " (3:1). Not for text.",
    "text": "{label} severity as coloured text (threat score, context line) on " + SURFACES + ".",
    "container": "{label} badge, icon tile and banner background.",
    "onContainer": "Text and glyph on `fy-threat-{key}-container`.",
}

FAMILY_USAGE = {
    "protocol": "{label} protocol hue: chip text and icon on `fy-surface`, on `fy-background` and on its own tint "
                "(`fy-opacity-tint` over `fy-surface`). Always with the protocol icon and name.",
    "status": "Subsystem status \"{label}\": chip and dot on `fy-surface`, on `fy-background` and on its own tint "
              "(`fy-opacity-tint` over `fy-surface`). Always with the word.",
    "signal": "Signal strength \"{label}\": signal indicator on `fy-surface`. Always with the dBm value.",
    "network": "Network generation {label}: label on `fy-surface` and on its own tint (`fy-opacity-tint` over "
               "`fy-surface`).",
}

# Map overlay categories (osmdroid overlays and their Compose legend). Drawn on map tiles, so
# every marker also carries a shape and the white outline.
MAP_USAGE = {
    "knownAlpr": "Known-camera layer: marker and cluster fill for a licence plate reader from the imported dataset.",
    "knownCamera": "Known-camera layer: marker and cluster fill for any other camera from the imported dataset.",
    "remoteIdDrone": "Drone Remote ID: marker for the drone's reported position.",
    "remoteIdOperator": "Drone Remote ID: marker for the operator's reported position and the line to the drone.",
    "adsbAircraft": "Aircraft layer (ADS-B): marker fill and trail of an aircraft in the air. Always with the aircraft "
                    "glyph, the white outline and a text label; a stale position is dashed and labelled, not recoloured.",
    "adsbGround": "Aircraft layer (ADS-B): marker fill of an aircraft that reports being on the ground. Always with the "
                  "smaller glyph and the words \"on ground\" in the label.",
    "markerOutline": "Outline and glyph on every map marker, so it reads on light and dark tiles.",
}

SIZE_USAGE = {
    "touchTarget": "Minimum width and height of every interactive element.",
    "rowMinHeight": "Minimum height of a settings row.",
    "iconXs": "Icons inside chips and compact badges.",
    "iconSm": "Icons in badges, buttons and section headers.",
    "iconMd": "Default icon size.",
    "iconLg": "Spinner and large glyphs.",
    "iconXl": "Icon of an empty or error state.",
    "avatar": "Severity icon tile in cards.",
    "severityStripe": "Width of the severity stripe on a finding card.",
    "statusDot": "Status dot inside a chip.",
}

OPACITY_USAGE = {
    "disabled": "Disabled content and controls.",
    "muted": "De-emphasised content.",
    "tint": "Chip and tinted-button background: the chip's own colour at this alpha over `fy-surface`.",
    "tintStrong": "Stronger tint for pressed or selected tinted fills.",
    "scrim": "Scrim behind dialogs and sheets.",
}

TYPE_GROUPS = [("Display", "display"), ("Headline", "headline"), ("Title", "title"), ("Body", "body"),
               ("Label", "label"), ("Data", "data")]

DEFAULT_PREVIEW_HEIGHT = 360


class BuildError(SystemExit):
    def __init__(self, message):
        super().__init__("design_system_artifact: " + message)


# --------------------------------------------------------------------------- tokens.json (list shape)

def token_name(css_var: str) -> str:
    return css_var[2:] if css_var.startswith("--") else css_var


def sentence(text: str) -> str:
    text = text.strip()
    text = text[0].upper() + text[1:]
    return text if text.endswith(".") else text + "."


def color_usage(path) -> str:
    family = path[0]
    if family == "scheme":
        return SCHEME_USAGE[path[1]]
    if family == "threat":
        return THREAT_USAGE[path[2]].format(label=dt.THREAT_LABEL[path[1]], range=dt.THREAT_RANGE[path[1]],
                                            key=path[1])
    if family == "protocol":
        return FAMILY_USAGE[family].format(label=dt.PROTOCOL_META[path[1]][0])
    if family == "map":
        return MAP_USAGE[path[1]]
    return FAMILY_USAGE[family].format(label=dt.FAMILY_LABELS[family][path[1]])


def css_constants(tokens: dict):
    """Font stacks and shadow tints are defined once, in design_tokens.gen_css: read them from there."""
    css = dt.gen_css(tokens)
    fonts = {key: re.search(rf"--fy-font-{key}: (.*);", css).group(1) for key in ("default", "mono")}
    tints = re.findall(r"--fy-shadow-color: (\d+) (\d+) (\d+);", css)
    return fonts, {"dark": tints[0], "light": tints[1]}


def shadow_value(dp: int, tint) -> str:
    """design_tokens.css_shadow with the theme's shadow tint written out (the format takes no var())."""
    return re.sub(r"rgb\(var\(--fy-shadow-color\) / ([0-9.]+)\)",
                  lambda m: f"rgba({tint[0]}, {tint[1]}, {tint[2]}, {m.group(1)})", dt.css_shadow(dp))


def build_tokens(tokens: dict, ref: str | None) -> dict:
    fonts, tints = css_constants(tokens)
    dark, light = tokens["color"]["dark"], tokens["color"]["light"]
    light_flat = dict(dt.flatten(light))

    colors = []
    for path, value in dt.flatten(dark):
        colors.append({"name": token_name(dt.color_css(path)),
                       "value": {"dark": value.lower(), "light": light_flat[path].lower()},
                       "usage": color_usage(path)})

    groups = []
    for title, prefix in TYPE_GROUPS:
        styles = []
        for name, spec in tokens["typography"].items():
            if not name.startswith(prefix):
                continue
            mono = spec["family"] == "mono"
            accessor = ("FlockTheme" if mono else "MaterialTheme") + ".typography." + name
            styles.append({
                "name": "t-" + dt.kebab(name),
                "fontSize": f"{spec['size']}px",
                "lineHeight": f"{spec['lineHeight']}px",
                "fontWeight": spec["weight"],
                "letterSpacing": f"{spec['tracking']}px",
                "sample": "A4:CF:12:8B:01:7E  -67 dBm" if mono else "Watch the Watchers",
                "usage": sentence(dt.TYPE_USE[name]) + f" Compose: `{accessor}`. Sizes are sp.",
            })
        if styles:
            groups.append({"name": title, "family": "mono" if prefix == "data" else "default", "styles": styles})
    styled = sum(len(g["styles"]) for g in groups)
    if styled != len(tokens["typography"]):
        raise BuildError(f"{len(tokens['typography']) - styled} type styles fit no group in TYPE_GROUPS")

    def lengths(family, prefix, usage, unit="px"):
        return [{"name": f"fy-{prefix}-{dt.kebab(key)}", "value": f"{value}{unit}", "usage": sentence(usage[key])}
                for key, value in tokens[family].items()]

    spacing_use = dict(dt.SPACING_USE, none="No gap")
    meta = {
        "source": "code",
        "generator": "scripts/design_system_artifact.py",
        "paths": {"tokens": ["design-system/tokens/tokens.json"],
                  "components": ["design-system/src/cards", "design-system/src/base.css"],
                  "docs": ["design-system/src/artifact/README.md", "design-system/ADOPTION.md"]},
        "units": "1dp = 1px, 1sp = 1px",
    }
    if ref:
        meta["ref"] = ref
    return {
        "name": SYSTEM_NAME,
        "version": tokens["meta"]["version"],
        "color": {"themes": THEMES, "tokens": colors},
        "type": {"fonts": [], "families": {"default": fonts["default"], "mono": fonts["mono"]}, "groups": groups},
        "spacing": {"tokens": lengths("spacing", "space", spacing_use)},
        "radius": {"tokens": lengths("radius", "radius", dt.RADIUS_USE)},
        "shadow": {"note": "CSS rendition of the app's elevation levels (dp).", "tokens": [
            {"name": f"fy-elevation-{dt.kebab(key)}",
             "value": {theme["id"]: shadow_value(value, tints[theme["id"]]) for theme in THEMES},
             "usage": f"Elevation {value} dp: {dt.ELEVATION_USE[key]}."}
            for key, value in tokens["elevation"].items()]},
        "size": {"tokens": lengths("size", "size", SIZE_USAGE)},
        "opacity": {"tokens": [{"name": f"fy-opacity-{dt.kebab(key)}", "value": str(value),
                                "usage": OPACITY_USAGE[key]} for key, value in tokens["opacity"].items()]},
        "meta": meta,
    }


# --------------------------------------------------------------------------- tokens.css (as the page compiles it)

def themed(token, theme_id):
    value = token["value"]
    return value if isinstance(value, str) else value.get(theme_id, value[THEMES[0]["id"]])


def build_tokens_css(listed: dict) -> str:
    first = THEMES[0]["id"]
    themed_tokens = listed["color"]["tokens"] + listed["shadow"]["tokens"]
    out = [f"/* {SYSTEM_NAME} — generated from tokens.json */",
           f':root, [data-theme="{first}"] {{']
    out += [f"  --{t['name']}: {themed(t, first)};" for t in themed_tokens]
    out.append("}")
    for theme in THEMES[1:]:
        out.append(f'[data-theme="{theme["id"]}"] {{')
        out += [f"  --{t['name']}: {themed(t, theme['id'])};" for t in themed_tokens]
        out.append("}")
    out.append(":root {")
    for family in ("spacing", "radius", "size", "opacity"):
        out += [f"  --{t['name']}: {t['value']};" for t in listed[family]["tokens"]]
    out += [f"  --font-{key}: {stack};" for key, stack in listed["type"]["families"].items()]
    out.append("}")
    for group in listed["type"]["groups"]:
        for style in group["styles"]:
            out.append(f".{style['name']} {{ font-family: var(--font-{group['family']}); "
                       f"font-size: {style['fontSize']}; line-height: {style['lineHeight']}; "
                       f"font-weight: {style['fontWeight']}; letter-spacing: {style['letterSpacing']}; }}")
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- components

def for_page(text: str) -> str:
    """The page declares font families as --font-<key>; the cards call them --fy-font-<key>."""
    return text.replace("--fy-font-", "--font-")


def build_bundle_css(tokens: dict) -> str:
    out = ["/* Flock You component styles for the previews. Built from design-system/src/base.css by",
           "   scripts/design_system_artifact.py; loaded after tokens.css. Static renditions of Compose components. */",
           '[data-theme="dark"] { color-scheme: dark; }',
           '[data-theme="light"] { color-scheme: light; }',
           "/* motion durations: the token format has no motion family, so they are declared here */",
           ":root {"]
    out += [f"  --fy-motion-{dt.kebab(key)}: {value}ms;" for key, value in tokens["motion"].items()]
    out.append("}")
    return "\n".join(out) + "\n" + for_page(dt.BASE_CSS.read_text(encoding="utf-8"))


def component_name(stem: str) -> str:
    stem = re.sub(r"^(component|pattern)-", "", stem)
    return "".join(part.capitalize() for part in stem.split("-"))


def preview_doc(group: str, height: int, title: str, body: str) -> str:
    return (f'<!-- @dsCard group="{dt.esc(group)}" height={height} -->\n'
            "<!doctype html>\n"
            '<html lang="en">\n'
            f'<head><meta charset="utf-8"><title>{dt.esc(title)} — preview</title></head>\n'
            "<body>\n"
            '<div id="root">\n'
            f"{body.rstrip()}\n"
            "</div>\n"
            "</body>\n"
            "</html>\n")


def component_readme(title: str, description: str, source: str) -> str:
    return (f"# {title}\n\n{sentence(description)}\n\n"
            "The preview is a static HTML rendition of the Compose UI, styled only by the system's tokens. "
            "Build with the composable named above and pass it the app's own data; do not copy the HTML.\n\n"
            f"Source of this card: `{source}`.\n")


def build_components(tokens: dict) -> dict:
    """Return {path under project/: text} for every component folder."""
    icons = json.loads(dt.ICONS_JSON.read_text(encoding="utf-8"))
    out, seen = {}, {}
    for path in sorted(dt.CARDS_SRC.glob("*.html")):
        meta, fragment = dt.parse_fragment(path)
        name = component_name(path.stem)
        if not COMPONENT_RE.match(name) or name == "Cover":
            raise BuildError(f"{path.name} gives the component name '{name}', which is not usable")
        if name in seen:
            raise BuildError(f"{path.name} and {seen[name]} both give the component name '{name}'")
        seen[name] = path.name
        height = int(meta.get("height", DEFAULT_PREVIEW_HEIGHT))
        body = for_page(dt.expand_icons(fragment, icons))
        source = f"design-system/src/cards/{path.name}"
        out[f"components/{name}/preview.html"] = preview_doc(meta["group"], height, meta["title"], body)
        out[f"components/{name}/README.md"] = component_readme(meta["title"], meta["description"], source)

    out["components/Iconography/preview.html"] = preview_doc(
        "Iconography", 1256, "Iconography", for_page(dt.card_icons(tokens, THEMES[0]["id"], icons)))
    out["components/Iconography/README.md"] = (
        "# Iconography\n\nThe severity, protocol and action glyphs the app uses, each with its Material icon name.\n\n"
        "The app draws Material Icons (filled) from Compose `material-icons-extended`. The glyphs shown here are "
        "inline stand-ins made for the previews: use the Material icon named under each one, not these paths.\n\n"
        "Source of this card: `design-system/src/icons.json`.\n")

    cover = ARTIFACT_SRC / "cover.html"
    out["components/Cover/preview.html"] = for_page(cover.read_text(encoding="utf-8"))
    out["components/bundle.css"] = build_bundle_css(tokens)
    return out


# --------------------------------------------------------------------------- README and index

def build_readme(tokens: dict) -> str:
    text = (ARTIFACT_SRC / "README.md").read_text(encoding="utf-8")
    marker = "<!-- generated:motion -->"
    if marker not in text:
        raise BuildError(f"design-system/src/artifact/README.md lacks the {marker} line")
    rows = ["| Duration | ms | Use |", "|---|---|---|"]
    rows += [f"| `motion.{key}` | {value} | {sentence(dt.MOTION_USE[key])} |" for key, value in tokens["motion"].items()]
    return text.replace(marker, "\n".join(rows))


def build_index(at: str, created_at: str, by: str, note: str) -> dict:
    return {
        "v": 3,
        "layout": "files",
        "createdOnFiles": {"v": 1, "at": created_at},
        "title": SYSTEM_NAME,
        "namespace": NAMESPACE,
        "libraries": [],
        "editing": "code",  # synced from code: the page is read-only, changes are made in the repository
        "sections": {},
        "groups": [],
        "assetGroups": {},
        "blobs": {},
        "docs": {"sections": []},
        "lastChange": {"by": by, "at": at, "via": "Claude Code · scripts/design_system_artifact.py", "note": note},
    }


# --------------------------------------------------------------------------- validation

def font_stack_allowed(key: str, stack: str) -> bool:
    names = [name.strip().strip('"') for name in stack.split(",")]
    return (key in FONT_FAMILIES and names[0] == FONT_FAMILIES[key]
            and stack.startswith(f'"{FONT_FAMILIES[key]}",') and all(n in FONT_FALLBACKS for n in names[1:]))


def validate(files: dict) -> list:
    problems = []
    listed = json.loads(files["tokens.json"])
    theme_ids = [t["id"] for t in listed["color"]["themes"]]
    names = set()
    families = [k for k, v in listed.items() if isinstance(v, dict) and "tokens" in v]
    if len(families) > 12:
        problems.append(f"{len(families)} token families (cap 12)")
    for family in families:
        entries = listed[family]["tokens"]
        cap = 600 if family == "color" else 60
        if len(entries) > cap:
            problems.append(f"{family}: {len(entries)} tokens (cap {cap})")
        for token in entries:
            name = token["name"]
            if not NAME_RE.match(name):
                problems.append(f"{family}: bad token name '{name}'")
            if name in names:
                problems.append(f"duplicate token name '{name}'")
            names.add(name)
            if not token.get("usage") or len(token["usage"]) > 1000:
                problems.append(f"{name}: usage note missing or too long")
            values = token["value"].values() if isinstance(token["value"], dict) else [token["value"]]
            if isinstance(token["value"], dict) and set(token["value"]) != set(theme_ids):
                problems.append(f"{name}: not a value for every theme")
            for value in values:
                if family == "color" and not HEX_RE.match(value):
                    problems.append(f"{name}: colour '{value}' is not #rrggbb")
                if "var(" in value or "url(" in value or len(value) > 400:
                    problems.append(f"{name}: value '{value}' is not allowed")
    styles = [s for g in listed["type"]["groups"] for s in g["styles"]]
    if len(listed["type"]["groups"]) > 12 or len(styles) > 80:
        problems.append("too many type groups or styles")
    style_names = [s["name"] for s in styles]
    for name in style_names:
        if not NAME_RE.match(name) or style_names.count(name) > 1:
            problems.append(f"type style name '{name}' is bad or repeated")
    for key, stack in listed["type"]["families"].items():
        if (len(stack) > 200 or re.search(r"[;{}<>\\()]", stack) or stack.count('"') % 2
                or not font_stack_allowed(key, stack)):
            problems.append(f"font stack '{key}' is not allowed: {stack}")

    declared = set(re.findall(r"--([A-Za-z0-9_.-]+)\s*:", files["tokens.css"] + files["components/bundle.css"]))
    for path, text in files.items():
        if path.endswith("preview.html"):
            first = text.split("\n", 1)[0]
            if not re.match(r"^<!-- @dsCard (group=\"[^\"]+\" )?height=\d+ -->$", first):
                problems.append(f"{path}: line 1 is not the @dsCard marker")
            if FORBIDDEN_TAGS.search(text) or re.search(r"\b(src|href)\s*=\s*[\"']?(https?:)?//", text):
                problems.append(f"{path}: a frame or an external reference")
            if len(text.encode("utf-8")) > 256 * 1024:
                problems.append(f"{path}: over 256 KB")
        if path.endswith((".html", ".css")):
            body = re.sub(r"--[A-Za-z0-9_.-]+\s*:", "", text)
            for used in set(re.findall(r"var\(--([A-Za-z0-9_.-]+)", body)):
                local = re.search(rf"--{re.escape(used)}\s*:", text)
                if used not in declared and not local:
                    problems.append(f"{path}: var(--{used}) is declared nowhere")
    for name in REQUIRED_COMPONENTS:
        if f"components/{name}/preview.html" not in files:
            problems.append(f"components/{name}: required card missing from design-system/src/cards")
    if "components/Cover/README.md" in files:
        problems.append("components/Cover must hold preview.html only")
    for path in files:
        if path.startswith("components/") and path.endswith("preview.html") and "/Cover/" not in path:
            if path.replace("preview.html", "README.md") not in files:
                problems.append(f"{path}: no README.md beside it")
    cover = files["components/Cover/preview.html"]
    if dt.LITERAL_COLOR.search(re.sub(r"url\(#\w+\)", "", cover)):
        problems.append("components/Cover/preview.html: literal colour, use a token")
    if len(files["README.md"].encode("utf-8")) > 200 * 1024:
        problems.append("README.md: over 200 KB")
    if files["README.md"].lstrip().startswith("#"):
        problems.append("README.md: starts with a title (the page shows the system's name)")
    return problems


# --------------------------------------------------------------------------- driver

def build(by: str, at: str, created_at: str, ref: str | None) -> dict:
    tokens = dt.load_tokens()
    listed = build_tokens(tokens, ref)
    files = {
        "tokens.json": json.dumps(listed, indent=1, ensure_ascii=False) + "\n",
        "tokens.css": build_tokens_css(listed),
        "README.md": build_readme(tokens),
        "ADOPTION.md": (dt.DS / "ADOPTION.md").read_text(encoding="utf-8"),
    }
    files.update(build_components(tokens))
    counts = {family: len(value["tokens"]) for family, value in listed.items()
              if isinstance(value, dict) and "tokens" in value}
    note = (f"Built from code{' at ' + ref if ref else ''}: " + ", ".join(f"{n} {f}" for f, n in counts.items())
            + f", {sum(len(g['styles']) for g in listed['type']['groups'])} type styles, "
            + f"{sum(1 for p in files if p.endswith('preview.html')) - 1} components.")
    files["design-system.json"] = json.dumps(build_index(at, created_at, by, note), indent=1, ensure_ascii=False) + "\n"
    return files


def main(argv) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--out", required=True, help="output directory; <out>/project is replaced")
    parser.add_argument("--by", default="Claude", help="name for the index's lastChange.by")
    parser.add_argument("--at", help="ISO-8601 time of this build (default: now, UTC)")
    parser.add_argument("--created-at", help="createdOnFiles.at of the live index when republishing (default: --at)")
    parser.add_argument("--ref", help="what the tree was built from, e.g. feat/design@1a2b3c4")
    args = parser.parse_args(argv)

    failures = dt.contrast_failures(dt.load_tokens())
    if failures:
        for failure in failures:
            print("CONTRAST FAIL " + failure)
        return 1
    at = args.at or datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    files = build(args.by, at, args.created_at or at, args.ref)
    problems = validate(files)
    for problem in problems:
        print("INVALID " + problem)
    if problems:
        return 1

    project = Path(args.out).resolve() / "project"
    if project.exists():
        shutil.rmtree(project)
    for path, text in files.items():
        target = project / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    previews = sorted(p.split("/")[1] for p in files if p.endswith("preview.html"))
    print(f"wrote {len(files)} files to {project}")
    print(f"components ({len(previews) - 1} + Cover): " + ", ".join(n for n in previews if n != "Cover"))
    print("publish every file as project/<path>; project/design-system.json goes last")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
