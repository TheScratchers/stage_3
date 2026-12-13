"""Draws the deployment diagrams of the report: design-a.svg and design-b.svg.

Usage, from the repository root:  python documents/report/figures/diagrams.py

The hosts and addresses are those of the lab session of 2026-12-11 (benchmarks/results/hosts/ and
devops/deployment/cluster.env). Only the standard library is used.
"""
from pathlib import Path
from xml.sax.saxutils import escape

OUT = Path(__file__).resolve().parent
W, H = 1200, 740

NODES = [
    ("n1", "PC-1512", "10.22.146.112", ["Gateway (Nginx + consul-template) :80", "Consul server", "ActiveMQ broker (primary)"]),
    ("n2", "PC-1513", "10.22.146.113", ["Consul server", "ActiveMQ broker (failover)"]),
    ("n3", "PC-1514", "10.22.146.114", ["Consul server"]),
]

INK, MUTED, LINE = "#1f2933", "#52606d", "#9aa5b1"
NODE_FILL, INFRA_FILL, WORKER_FILL = "#f5f7fa", "#e4e7eb", "#ffffff"
ROLE = {"crawler": "#d9ead3", "indexer": "#fce5cd", "search": "#cfe2f3"}
ACCENT_A, ACCENT_B = "#2f6f9f", "#b45f06"


def text(x, y, s, size=13, weight="normal", anchor="start", fill=INK, italic=False):
    style = ' font-style="italic"' if italic else ""
    return (f'<text x="{x}" y="{y}" font-size="{size}" font-weight="{weight}" text-anchor="{anchor}" '
            f'fill="{fill}"{style}>{escape(s)}</text>')


def rect(x, y, w, h, fill, stroke=LINE, rx=6, dash=False, width=1.2):
    d = ' stroke-dasharray="5 4"' if dash else ""
    return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{rx}" fill="{fill}" stroke="{stroke}" stroke-width="{width}"{d}/>'


def arrow(x1, y1, x2, y2, color=INK, dash=False, both=False, width=1.4):
    d = ' stroke-dasharray="6 4"' if dash else ""
    start = ' marker-start="url(#head-start)"' if both else ""
    return (f'<line x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}" stroke="{color}" stroke-width="{width}"{d}'
            f' marker-end="url(#head)"{start}/>')


def polyline(points, color=INK, width=1.3, end=True):
    pts = " ".join(f"{x},{y}" for x, y in points)
    marker = ' marker-end="url(#head)"' if end else ""
    return f'<polyline points="{pts}" fill="none" stroke="{color}" stroke-width="{width}"{marker}/>'


def draw(design):
    a = design == "a"
    accent = ACCENT_A if a else ACCENT_B
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}" '
           f'font-family="Segoe UI, Helvetica, Arial, sans-serif">',
           '<defs><marker id="head" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">'
           f'<path d="M0,0 L9,4.5 L0,9 z" fill="context-stroke"/></marker>'
           '<marker id="head-start" markerWidth="9" markerHeight="9" refX="1" refY="4.5" orient="auto">'
           '<path d="M9,0 L0,4.5 L9,9 z" fill="context-stroke"/></marker></defs>',
           f'<rect width="{W}" height="{H}" fill="#ffffff"/>']

    title = ("Design A: complete local index copies (INDEX_BACKEND=sqlite)" if a
             else "Design B: distributed in-memory index (INDEX_BACKEND=hazelcast)")
    out.append(text(30, 34, title, 20, "bold"))

    # Client, at the top right of n1, enters through the gateway.
    out.append(rect(260, 50, 200, 32, "#ffffff", INK))
    out.append(text(360, 71, "Client: GET /api/search", 13, anchor="middle"))
    out.append(arrow(360, 82, 360, 168, color=INK))

    col_w, gap, x0, top = 360, 30, 30, 112
    role_y = {"search": 316, "indexer": 414, "crawler": 512}
    role_h = 78
    bus_y = 264
    centres = []
    for i, (node, host, ip, infra) in enumerate(NODES):
        x = x0 + i * (col_w + gap)
        centres.append(x)
        out.append(rect(x, top, col_w, 510, NODE_FILL, "#7b8794", rx=10, width=1.6))
        out.append(text(x + 14, top + 26, f"{node}  ·  {host}  ·  {ip}", 15, "bold"))
        out.append(text(x + 14, top + 44, "8 CPUs, 16 GB, Docker 29.4.1", 12, fill=MUTED))
        iy = top + 58
        for k, item in enumerate(infra):
            out.append(rect(x + 14, iy + k * 30, col_w - 28, 24, INFRA_FILL, rx=4))
            out.append(text(x + 24, iy + k * 30 + 17, item, 12, "bold" if item.startswith("Gateway") else "normal"))
        out.append(rect(x + 14, 276, col_w - 28, 330, WORKER_FILL, "#3e4c59", rx=8))
        out.append(text(x + 26, 298, f"worker {node}-w1: one container, one JVM per role", 12.5, "bold"))
        for role, y in role_y.items():
            out.append(rect(x + 26, y, col_w - 52, role_h, ROLE[role], rx=6))
            port = {"crawler": 7001, "indexer": 7002, "search": 7003}[role]
            out.append(text(x + 38, y + 20, f"{role}  :{port}", 13.5, "bold"))
            lines = {
                "crawler": ["datalake: the books this node holds", "(each book on 2 of the 3 nodes)",
                            "publishes BookDownloaded to the broker"],
                "indexer": (["datamart.db: the books it indexed, as", "numbered changes (index_origin, version)",
                             "consumes books.downloaded"] if a else
                            ["embedded Hazelcast member :5701", "partitions of books / postings / book_terms",
                             "consumes books.downloaded"]),
                "search": (["search-copy.db: complete copy of the index", "pulls the changes it is missing",
                            "/ready: caught up, lag < INDEX_MAX_LAG_SECONDS"] if a else
                           ["Hazelcast client: holds no index data", "reads each term from the member that owns it",
                            "/ready: client connected to the cluster"]),
            }[role]
            for k, line in enumerate(lines):
                out.append(text(x + 38, y + 38 + k * 15, line, 11.5, fill=MUTED))
        # Drop from the gateway bus into the search instance of this node.
        cx = x + col_w / 2
        out.append(arrow(cx, bus_y, cx, role_y["search"], color=INK, width=1.3))
        # Inside the node: A, changes flow from the indexer to the copy; B, the client reads the members.
        mid = x + col_w - 70
        if a:
            out.append(arrow(mid, role_y["indexer"], mid, role_y["search"] + role_h, color=accent, dash=True))
        else:
            out.append(arrow(mid, role_y["search"] + role_h, mid, role_y["indexer"], color=accent, dash=True))

    # Gateway bus: out of the gateway box, down the gap between n1 and n2, then across every node.
    gx = x0 + col_w - 14
    out.append(polyline([(gx, 182), (x0 + col_w + gap / 2, 182), (x0 + col_w + gap / 2, bus_y)], end=False))
    out.append(polyline([(centres[0] + col_w / 2, bus_y), (centres[2] + col_w / 2, bus_y)], end=False))

    # Cross-node data paths.
    for i in range(2):
        xa, xb = centres[i] + col_w - 26, centres[i + 1] + 26
        yc = role_y["crawler"] + 52
        out.append(arrow(xa, yc, xb, yc, color="#38761d", dash=True, both=True))
        if a:
            ys = role_y["search"] + 52
            out.append(arrow(xa, ys, xb, ys, color=accent, dash=True, both=True))
        else:
            yi = role_y["indexer"] + 52
            out.append(arrow(xa, yi, xb, yi, color=accent, width=2.4, both=True))

    # Legend.
    ly = 652
    out.append(text(30, ly, "Black: the gateway on n1 sends each request to a ready search instance (Consul catalog, random two least_conn)", 12))
    out.append(text(30, ly + 18, "Green dashed: PUT /documents, the second replica of every book (DATALAKE_REPLICAS=2)", 12, fill="#38761d"))
    if a:
        out.append(text(30, ly + 36, "Blue dashed: each search copy pulls GET /index/versions and /index/changes from its INDEX_PEERS, the indexers and the other copies", 12, fill=accent))
    else:
        out.append(text(30, ly + 36, "Orange: one Hazelcast cluster of the three indexers, 1 synchronous backup on another host; dashed: search clients read from every member", 12, fill=accent))
    out.append(text(30, ly + 54, "Every role registers in its node's Consul agent with a check on GET /ready; brokers: failover:(tcp://n1:61616,tcp://n2:61616)", 12, fill=MUTED))
    out.append("</svg>")
    (OUT / f"design-{design}.svg").write_text("\n".join(out), encoding="utf-8")


if __name__ == "__main__":
    for d in ("a", "b"):
        draw(d)
        print(f"Written {OUT / f'design-{d}.svg'}")
