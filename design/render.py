import sys
from playwright.sync_api import sync_playwright
src,out,w=sys.argv[1],sys.argv[2],int(sys.argv[3]) if len(sys.argv)>3 else 420
with sync_playwright() as p:
    b=p.chromium.launch(); pg=b.new_page(viewport={'width':w,'height':900},device_scale_factor=2)
    import os; pg.goto('file://'+os.path.abspath(src)); pg.wait_for_timeout(400)
    pg.screenshot(path=out,full_page=True); b.close()
