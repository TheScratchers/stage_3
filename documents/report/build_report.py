"""Build the Stage 3 report as one PDF from the Markdown sections of this folder.

Usage, from the repository root:
    python -m pip install markdown
    python documents/report/build_report.py [--chrome PATH] [--out documents/report/stage3-report.pdf]
                                            [--ids FILE]

--ids adds an ID column to the member table of the cover. FILE has one "name;ID" line per member, with
the name exactly as in cover.md. The IDs are personal data: keep FILE out of the repository and use
--out to write that PDF outside it too (the committed PDF has no IDs).

The sections are joined in the order of SECTIONS, converted to HTML (python-markdown, with tables and
fenced code), the SVG figures are inlined, links to files of the repository become GitHub links, and
Chrome or Edge in headless mode prints the HTML to PDF.
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import markdown

HERE = Path(__file__).resolve().parent
REPO = "https://github.com/TheScratchers/stage_3/blob/main/"
SECTIONS = ["cover.md", "objectives.md", "deployment.md", "ingestion.md", "faults.md",
            "benchmark.md", "growing-index.md"]
BROWSERS = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    "/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser",
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
]

CSS = """
@page { size: A4; margin: 18mm 16mm 18mm 16mm; }
body { font-family: "Segoe UI", "Helvetica Neue", Arial, sans-serif; font-size: 10pt; line-height: 1.45;
       color: #1d2330; }
h1 { font-size: 20pt; margin: 0 0 8pt; }
h2 { font-size: 15pt; margin: 18pt 0 6pt; border-bottom: 1px solid #c9d1dc; padding-bottom: 3pt;
     break-before: page; }
h3 { font-size: 12pt; margin: 14pt 0 4pt; }
h4 { font-size: 10.5pt; margin: 12pt 0 4pt; }
h2, h3, h4 { break-after: avoid; }
.cover h2 { break-before: auto; }
p, li { orphans: 3; widows: 3; }
table { border-collapse: collapse; width: 100%; margin: 6pt 0 10pt; font-size: 8pt; }
th, td { border: 1px solid #c9d1dc; padding: 3pt 4pt; vertical-align: top; text-align: left; }
th { background: #eef2f7; }
tr { break-inside: avoid; }
code { font-family: Consolas, "DejaVu Sans Mono", monospace; font-size: 8.5pt; background: #f2f4f7;
       padding: 0 2pt; border-radius: 2pt; overflow-wrap: anywhere; }
pre { background: #f2f4f7; padding: 6pt; font-size: 8pt; white-space: pre-wrap; break-inside: avoid; }
pre code { background: none; padding: 0; }
a { color: #1f5fa8; text-decoration: none; overflow-wrap: anywhere; }
.figure svg { width: 100%; height: auto; }
.toc { margin: 8pt 0; font-size: 9pt; line-height: 1.25; }
.toc ul { list-style: none; padding-left: 12pt; margin: 0; }
.toc > ul { padding-left: 0; }
"""


def find_browser(given):
    for path in ([given] if given else []) + BROWSERS:
        if path and os.path.exists(path):
            return path
    for name in ("google-chrome", "chromium", "msedge", "chrome"):
        if shutil.which(name):
            return shutil.which(name)
    sys.exit("No Chrome, Chromium or Edge found: pass --chrome PATH")


def repo_link(match):
    text, target = match.group(1), match.group(2)
    if re.match(r"[a-z]+:|#", target) or target.startswith("figures/"):
        return match.group(0)
    path = os.path.normpath(os.path.join("documents/report", target)).replace("\\", "/")
    if target.startswith("documents/") or target.startswith("benchmarks/") or target.startswith("devops/"):
        path = target
    return f"[{text}]({REPO}{path})"


def inline_figures(html):
    def repl(m):
        svg = (HERE / m.group(1)).read_text(encoding="utf-8")
        svg = re.sub(r"<\?xml[^>]*>", "", svg)
        return f'<div class="figure">{svg}</div>'
    return re.sub(r'<p><img alt="[^"]*" src="(figures/[^"]+\.svg)" ?/?></p>', repl, html)


def add_ids(cover, ids_file):
    ids = dict(line.split(";", 1) for line in ids_file.read_text(encoding="utf-8").splitlines() if ";" in line)
    out = []
    for line in cover.splitlines():
        if line.startswith("| Member | Area |"):
            line = "| Member | ID | Area |"
        elif line.startswith("|---|---|"):
            line = "|---|---|---|"
        elif line.startswith("| ") and line.split("|")[1].strip() in ids:
            cells = line.split("|")
            name = cells[1].strip()
            line = f"| {name} | {ids[name].strip()} |" + "|".join(cells[2:])
        out.append(line)
    missing = [n for n in ids if n not in cover]
    if missing:
        sys.exit(f"Names not found in cover.md: {missing}")
    return "\n".join(out)


def toc(texts):
    items = []
    for text in texts:
        for level, title in re.findall(r"^(##|###) (.+)$", text, flags=re.M):
            title = re.sub(r"[`*]", "", title)
            items.append((len(level), title))
    out, depth = ["<div class='toc'><h3>Contents</h3><ul>"], 2
    for level, title in items:
        if level > depth:
            out.append("<ul>")
        elif level < depth:
            out.append("</ul>")
        depth = level
        out.append(f"<li>{title}</li>")
    out.append("</ul>" * (depth - 1) + "</div>")
    return "".join(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--chrome")
    ap.add_argument("--out", default=str(HERE / "stage3-report.pdf"))
    ap.add_argument("--ids")
    args = ap.parse_args()

    texts = [(HERE / name).read_text(encoding="utf-8") for name in SECTIONS]
    if args.ids:
        texts[0] = add_ids(texts[0], Path(args.ids))
    texts = [re.sub(r"\[([^\]]+)\]\(([^)\s]+)\)", repo_link, t) for t in texts]
    md = lambda t: markdown.markdown(t, extensions=["tables", "fenced_code", "sane_lists"])
    body = f"<div class='cover'>{md(texts[0])}{toc(texts[1:])}</div>"
    body += "".join(md(t) for t in texts[1:])
    body = inline_figures(body)
    html = (f"<!DOCTYPE html><html lang='en'><head><meta charset='utf-8'>"
            f"<title>Stage 3 report – TheScratchers</title><style>{CSS}</style></head>"
            f"<body>{body}</body></html>")

    with tempfile.TemporaryDirectory() as tmp:
        page = Path(tmp) / "report.html"
        page.write_text(html, encoding="utf-8")
        out = Path(args.out).resolve()
        subprocess.run([find_browser(args.chrome), "--headless=new", "--disable-gpu",
                        "--no-pdf-header-footer", f"--print-to-pdf={out}", page.as_uri()],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print(f"Written {out}")


if __name__ == "__main__":
    main()
