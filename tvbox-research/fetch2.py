import json,ssl,sys,time,urllib.parse,urllib.request
sys.stdout.reconfigure(encoding="utf-8",errors="replace")
ctx=ssl.create_default_context(); ctx.check_hostname=False; ctx.verify_mode=ssl.CERT_NONE
def fix(u):
    p=urllib.parse.urlsplit(u); h=p.hostname or ""
    try: h=h.encode("idna").decode("ascii")
    except Exception: h=urllib.parse.quote(h,safe="")
    nl=h+((":%d"%p.port) if p.port else "")
    return urllib.parse.urlunsplit((p.scheme,nl,urllib.parse.quote(p.path,safe="/%"),urllib.parse.quote(p.query,safe="=&%"),""))
def g(u,t=40):
    r=urllib.request.Request(fix(u),headers={"User-Agent":"okhttp/4.9.1"})
    return urllib.request.urlopen(r,timeout=t,context=ctx).read(3000000)
for nm,u in [("香雅情","https://play.iptv365.org/香雅情/api.json"),("挺好分享","https://ztha.top/TVBox/thdjk.json"),("科技长青","https://13413.kstore.space/tv/changqing.json")]:
    for attempt in range(2):
        try:
            t0=time.time(); j=json.loads(g(u).decode("utf-8","replace").lstrip("\ufeff"))
            s=j.get("sites",[])
            print("✔ %-8s %dms sites=%d spider=%s"%(nm,int((time.time()-t0)*1000),len(s),(j.get("spider") or "")[:60]))
            print("     站点: %s"%" | ".join(str(x.get("name","")) for x in s)[:400])
            if nm=="香雅情":
                open("xiangyaqing.json","wb").write(json.dumps(j,ensure_ascii=False,indent=1).encode("utf-8"))
            break
        except Exception as e:
            if attempt==1: print("✘ %-8s %s"%(nm,str(e)[:70]))
            time.sleep(2)
