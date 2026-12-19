import os, sys, tempfile
os.environ["KIVY_NO_ARGS"]="1"
from kivy.config import Config
Config.set("graphics","width","360"); Config.set("graphics","height","760")
sys.path.insert(0,'/home/claude/app'); os.chdir('/home/claude/app')
import importlib.util
src = open('gallery.py').read().replace("Gallery().run()", "")
ns = {"__name__":"g"}; exec(compile(src,"gallery.py","exec"), ns)
Gallery, STATE = ns["Gallery"], ns["STATE"]
from kivy.clock import Clock
from kivy.base import EventLoop
from kivy.input.motionevent import MotionEvent
from kivy.core.window import Window
from ui import screens

calls=[]
class T(Gallery):
    def on_start(self): Clock.schedule_once(self.run_test, 1)
    def call(self, method="state", arg=None, **kw):
        calls.append((method,arg,kw)); return dict(STATE, apps=[f"pkg.app{i}\tApp {i:03d}\t" for i in range(200)]+["com.google.android.youtube\tYouTube\t"])
    def run_test(self,*_):
        self.step=1; self.draw()
        listing = self.page.children[0]
        n0 = len(listing.children)
        print("rows initially:", n0, "(200 apps, page of 30 + show more)")
        box = self.pinned.children[0]
        box.input.text = "you"
        Clock.schedule_once(self.after_type, .5)
    def after_type(self,*_):
        listing = self.page.children[0]
        print("rows after typing 'you':", len(listing.children), [w.children[1].children[1].text if hasattr(w,'children') and len(w.children)>1 else '' for w in listing.children][:1])
        # toggle without redraw
        self.pinned_before = self.pinned
        row = listing.children[0]
        calls.clear()
        row.children[0].on_release()
        print("toggle calls:", calls, "| same search widget kept (no redraw):", self.pinned is self.pinned_before)
        print("footer continue visible:", len(self.footer.children), "children")
        # wheel drag simulation
        self.step=8; self.tab="Home"; self.draw()
        screens.editor(self, 1)
        from kivy.uix.modalview import ModalView
        view=[w for w in Window.children if isinstance(w, ModalView)][0]
        from ui.wheel import Wheel
        def find(w, out):
            if isinstance(w, Wheel): out.append(w)
            for c in w.children: find(c,out)
        ws=[]; find(view, ws)
        w=ws[1]; print("wheels in editor:", len(ws), "start index", w.index)
        class Tch:  # minimal touch
            def __init__(s,x,y): s.pos=(x,y); s.x=x; s.y=y; s.button="left"; s.grab_current=None; s.ud={}
            def grab(s,o): s.grab_current=o
            def ungrab(s,o): s.grab_current=None
        import time
        t=Tch(w.center_x, w.center_y)
        w.on_touch_down(t)
        for k in range(1,9):
            t.y = w.center_y + k*20; t.pos=(t.x,t.y); t.grab_current=w; w.on_touch_move(t); time.sleep(.01)
        w.on_touch_up(t)
        Clock.schedule_once(lambda dt: (print("after flick up 160px:", ws[1].index, "(hour wheel, was 18)"), self.stop()), 1.2)
T().run()
