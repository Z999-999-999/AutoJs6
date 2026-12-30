#!/usr/bin/env python3
"""Generate built-in offline-doc HTML pages from docs/ocr-yolo-hid/*.md.

The generated pages land in modules/feature-docs/src/main/assets-src/ocr-yolo-hid/
and are merged into the offline documentation content at build time (see
modules/feature-docs/build.gradle.kts). Re-run after editing the markdown:

    python3 tools/docs/generate_builtin_docs.py

Only the subset of Markdown used by those documents is supported: headings,
paragraphs, lists, tables, fenced code, blockquotes, inline code/bold/links.
zh-CN: 由 docs/ocr-yolo-hid/*.md 生成内置离线文档 HTML 页, 构建时合并进
离线文档内容; 改完 markdown 后重跑本脚本.
"""

import html
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC_DIR = ROOT / "docs" / "ocr-yolo-hid"
OUT_DIR = ROOT / "modules" / "feature-docs" / "src" / "main" / "assets-src" / "ocr-yolo-hid"

# markdown file -> (html file, title)
PAGES = {
    "README.md": ("index.html", "OCR / YOLO / HID / IME 新增功能"),
    "SCRIPT-API-SPEC.md": ("script-api-spec.html", "脚本 API 规范"),
    "PACKAGING.md": ("packaging.html", "功能勾选与单 APK 打包"),
    "IME.md": ("ime.html", "内置双模式输入法"),
    "OFFICIAL-API-COVERAGE.md": ("official-api-coverage.html", "官方 API 文档覆盖索引"),
    "STATUS.md": ("status.html", "完成度与真机调试清单"),
    "CLOUD-CONTROL-DESIGN.md": ("cloud-control-design.html", "云控模式设计"),
    "ARCHITECTURE.md": ("architecture.html", "架构蓝图"),
}
LINK_MAP = {md: page for md, (page, _title) in PAGES.items()}

CSS = """
body{font-family:-apple-system,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;
margin:0;padding:16px;line-height:1.65;color:#1a1a1a;background:#fff;font-size:15px}
h1{font-size:22px;border-bottom:2px solid #e5e5e5;padding-bottom:8px}
h2{font-size:18px;margin-top:28px;border-bottom:1px solid #eee;padding-bottom:4px}
h3{font-size:16px;margin-top:22px}h4{font-size:15px}
code{background:#f3f3f3;padding:1px 5px;border-radius:4px;font-size:13px;word-break:break-all}
pre{background:#f6f8fa;padding:12px;border-radius:6px;overflow-x:auto}
pre code{background:none;padding:0;word-break:normal}
table{border-collapse:collapse;display:block;overflow-x:auto;margin:12px 0}
th,td{border:1px solid #ddd;padding:6px 10px;font-size:13px;vertical-align:top}
th{background:#f6f8fa}
blockquote{border-left:4px solid #ddd;margin:12px 0;padding:4px 12px;color:#555}
a{color:#0366d6;text-decoration:none}
.nav{margin-bottom:16px;font-size:13px}
@media (prefers-color-scheme:dark){
body{background:#121212;color:#e0e0e0}code{background:#2a2a2a}pre{background:#1e1e1e}
th{background:#1e1e1e}th,td{border-color:#333}h1,h2{border-color:#333}
blockquote{border-color:#444;color:#aaa}a{color:#58a6ff}}
"""


def inline(text: str) -> str:
    text = html.escape(text)
    text = re.sub(r"`([^`]+)`", r"<code>\1</code>", text)
    text = re.sub(r"\*\*([^*]+)\*\*", r"<strong>\1</strong>", text)

    def link(match: re.Match) -> str:
        label, target = match.group(1), match.group(2)
        base = target.split("#")[0]
        if base in LINK_MAP:
            target = LINK_MAP[base] + (("#" + target.split("#", 1)[1]) if "#" in target else "")
        elif base.endswith(".md"):
            return label
        return f'<a href="{target}">{label}</a>'

    text = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", link, text)
    return text


def convert(md: str) -> str:
    lines = md.split("\n")
    out: list[str] = []
    i = 0
    in_list: str | None = None

    def close_list() -> None:
        nonlocal in_list
        if in_list:
            out.append(f"</{in_list}>")
            in_list = None

    while i < len(lines):
        line = lines[i]
        if line.startswith("```"):
            close_list()
            i += 1
            code = []
            while i < len(lines) and not lines[i].startswith("```"):
                code.append(lines[i])
                i += 1
            i += 1
            out.append("<pre><code>" + html.escape("\n".join(code)) + "</code></pre>")
            continue
        heading = re.match(r"^(#{1,6})\s+(.*)$", line)
        if heading:
            close_list()
            level = len(heading.group(1))
            out.append(f"<h{level}>{inline(heading.group(2).strip())}</h{level}>")
            i += 1
            continue
        if re.match(r"^\s*(-{3,}|\*{3,})\s*$", line):
            close_list()
            out.append("<hr>")
            i += 1
            continue
        if line.startswith("|") and i + 1 < len(lines) and re.match(r"^\|[\s:|-]+\|$", lines[i + 1]):
            close_list()
            header = [c.strip() for c in line.strip().strip("|").split("|")]
            i += 2
            rows = []
            while i < len(lines) and lines[i].startswith("|"):
                rows.append([c.strip() for c in lines[i].strip().strip("|").split("|")])
                i += 1
            out.append("<table><thead><tr>" + "".join(f"<th>{inline(c)}</th>" for c in header) + "</tr></thead><tbody>")
            for row in rows:
                out.append("<tr>" + "".join(f"<td>{inline(c)}</td>" for c in row) + "</tr>")
            out.append("</tbody></table>")
            continue
        item = re.match(r"^\s*[-*]\s+(.*)$", line)
        ordered = re.match(r"^\s*\d+[.)]\s+(.*)$", line)
        if item or ordered:
            kind = "ul" if item else "ol"
            if in_list != kind:
                close_list()
                out.append(f"<{kind}>")
                in_list = kind
            text = (item or ordered).group(1)
            i += 1
            while i < len(lines) and lines[i].startswith("  ") and lines[i].strip() \
                    and not re.match(r"^\s*[-*]\s+", lines[i]) and not re.match(r"^\s*\d+[.)]\s+", lines[i]):
                text += " " + lines[i].strip()
                i += 1
            out.append(f"<li>{inline(text)}</li>")
            continue
        if line.startswith(">"):
            close_list()
            quote = []
            while i < len(lines) and lines[i].startswith(">"):
                quote.append(lines[i].lstrip("> ").rstrip())
                i += 1
            out.append(f"<blockquote>{inline(' '.join(quote))}</blockquote>")
            continue
        if not line.strip():
            close_list()
            i += 1
            continue
        close_list()
        para = [line.strip()]
        i += 1
        while i < len(lines) and lines[i].strip() and not re.match(
                r"^(#{1,6}\s|```|\||>|\s*[-*]\s|\s*\d+[.)]\s)", lines[i]):
            para.append(lines[i].strip())
            i += 1
        out.append(f"<p>{inline(' '.join(para))}</p>")
    close_list()
    return "\n".join(out)


def main() -> int:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for md_name, (html_name, title) in PAGES.items():
        src = SRC_DIR / md_name
        if not src.is_file():
            print(f"missing {src}", file=sys.stderr)
            return 1
        body = convert(src.read_text(encoding="utf-8"))
        nav = '<div class="nav"><a href="../index.html">离线文档首页</a> · ' \
              '<a href="index.html">新增功能文档</a></div>'
        page = (
            "<!doctype html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"utf-8\">\n"
            f"<title>{html.escape(title)} | AutoJs6 离线文档</title>\n"
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
            f"<style>{CSS}</style>\n</head>\n<body>\n{nav}\n{body}\n</body>\n</html>\n"
        )
        (OUT_DIR / html_name).write_text(page, encoding="utf-8")
        print(f"{md_name} -> {html_name} ({len(page)} chars)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
