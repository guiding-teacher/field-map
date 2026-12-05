# ينسخ الصفحة إلى أصول التطبيق ويضمّن المكتبات لتعمل دون إنترنت
import os, re, urllib.request

root = os.path.dirname(os.path.abspath(__file__))
assets = os.path.join(root, "app", "src", "main", "assets")
os.makedirs(os.path.join(assets, "lib"), exist_ok=True)
html = open(os.path.join(root, "..", "index.html"), encoding="utf-8").read()

for url in re.findall(r'(?:src|href)="(https://[^"]+\.(?:js|css))"', html):
    name = url.rsplit("/", 1)[1]
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(request, timeout=60) as response:
        open(os.path.join(assets, "lib", name), "wb").write(response.read())
    html = html.replace(url, "lib/" + name)

# رقم البناء يظهر داخل التطبيق للتأكد من تحديثه
number = os.environ.get("GITHUB_RUN_NUMBER")
if number:
    html = re.sub(r'const APP_VERSION = "([\d.]+)";', rf'const APP_VERSION = "\1.{number} (أندرويد)";', html)

open(os.path.join(assets, "index.html"), "w", encoding="utf-8").write(html)
