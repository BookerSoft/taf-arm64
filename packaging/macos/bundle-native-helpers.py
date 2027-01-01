#!/usr/bin/env python3
"""Copies native helpers and every non-system library they need to one folder, so that they run on a Mac without Homebrew.
usage: bundle-native-helpers.py SOURCE_DIR OUT_DIR"""
import os,re,shutil,subprocess as sp,sys
src,out=map(os.path.abspath,sys.argv[1:3]);lib=out+"/lib"
if os.path.isdir(src+"/lib") and os.path.isdir(src+"/platforms"): # already bundled (ta-native's lobby/universal-helpers.sh)
    for f in("talauncher","gpgnet4ta","maptool","lib","platforms"):sp.run(["ditto",f"{src}/{f}",f"{out}/{f}"],check=True)
    print("helpers copied with the libraries beside them");raise SystemExit
os.makedirs(lib,exist_ok=True)
run=lambda*a:sp.run(a,check=True,capture_output=True,text=True).stdout
def deps(f):return [l.split(" (")[0].strip() for l in run("otool","-L",f).splitlines()[1:] if " (" in l]
def rpaths(f):return re.findall(r"cmd LC_RPATH\n.*\n\s+path (.*?) \(",run("otool","-l",f))
def find(d,orig):
    o=os.path.dirname(orig)
    if d.startswith("@rpath/"):c=[r.replace("@loader_path",o)+d[6:] for r in rpaths(orig)]+[re.sub(r"/[^/]+\.framework/.*","",orig)+d[6:],"/opt/homebrew/lib"+d[6:]]
    else:c=[d.replace("@loader_path",o).replace("@executable_path",o)]
    for p in c:
        if os.path.exists(p):return os.path.realpath(p)
    raise SystemExit(f"{orig}: {d} not found")
done={}
def place(p):n=os.path.basename(p);return f"{n}.framework/Versions/5/{n}" if f"/{n}.framework/" in p else n
def take(orig,dest,prefix):
    shutil.copyfile(orig,dest);os.chmod(dest,0o755)
    ch=[]
    own=run("otool","-D",orig).splitlines()[1:] # a library lists itself first
    for d in deps(orig):
        if d in own or d.startswith(("/usr/lib","/System")):continue
        p=find(d,orig)
        if p==os.path.realpath(orig):continue
        n=os.path.basename(p)
        if n not in done:
            done[n]=p;t=f"{lib}/{place(p)}"
            if place(p)!=n: # Qt looks up its own framework bundles, so they keep their folders and Info.plist
                os.makedirs(os.path.dirname(t)+"/Resources");shutil.copyfile(os.path.dirname(p)+"/Resources/Info.plist",os.path.dirname(t)+"/Resources/Info.plist")
                w=f"{lib}/{n}.framework";os.symlink("5",w+"/Versions/Current");os.symlink("Versions/Current/"+n,w+"/"+n);os.symlink("Versions/Current/Resources",w+"/Resources")
            take(p,t,"@loader_path/../../../" if place(p)!=n else "@loader_path/")
        elif done[n]!=p:raise SystemExit(f"two libraries are called {n}")
        ch+=["-change",d,prefix+place(p)]
    if dest.startswith(lib) or dest.endswith(".dylib"):ch+=["-id","@executable_path/lib/"+os.path.relpath(dest,lib)]
    for r in rpaths(orig):ch+=["-delete_rpath",r]
    if ch:sp.run(["install_name_tool",*ch,dest],check=True,capture_output=True)
    sp.run(["codesign","-f","-s","-",dest.split("/Versions/")[0]],check=True,capture_output=True)
for f in("talauncher","gpgnet4ta","maptool"):take(f"{src}/{f}",f"{out}/{f}","@executable_path/lib/")
# The plugins of the same Qt that the helpers were linked to (Homebrew's, or qt.io's for the other processor).
qt=next((p.split("/lib/QtCore.framework/")[0] for n,p in done.items() if n=="QtCore"),"/opt/homebrew/opt/qt@5")
q=next((d for d in(qt+"/plugins/platforms","/opt/homebrew/opt/qt@5/plugins/platforms") if os.path.isdir(d)),"")
if not q:raise SystemExit("no Qt platform plugins found")
os.makedirs(out+"/platforms",exist_ok=True)
for n in("libqminimal.dylib","libqoffscreen.dylib","libqcocoa.dylib"):
    if os.path.exists(f"{q}/{n}"):take(os.path.realpath(f"{q}/{n}"),f"{out}/platforms/{n}","@loader_path/../lib/")
print(len(done),"libraries:"," ".join(sorted(done)))
