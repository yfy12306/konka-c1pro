import json,ssl,sys,urllib.request
sys.stdout.reconfigure(encoding="utf-8",errors="replace")
ctx=ssl.create_default_context(); ctx.check_hostname=False; ctx.verify_mode=ssl.CERT_NONE
def g(u):
    r=urllib.request.Request(u,headers={"User-Agent":"okhttp/4.9.1"})
    return urllib.request.urlopen(r,timeout=16,context=ctx).read(900000)
for nm,api in [("暴風","https://bfzyapi.com/api.php/provide/vod"),("非凡","http://cj.ffzyapi.com/api.php/provide/vod"),("量子","https://cj.lziapi.com/api.php/provide/vod")]:
    for suffix in ["?ac=list","?ac=videolist&t=1"]:
        try:
            j=json.loads(g(api+suffix).decode("utf-8","replace"))
            cls=j.get("class") or []
            if cls:
                print("%s [%s] 分类%d个:"%(nm,suffix,len(cls)))
                print("   "+" / ".join("%s:%s"%(c.get("type_id"),c.get("type_name")) for c in cls))
                break
        except Exception as e:
            print("%s %s ERR %s"%(nm,suffix,str(e)[:50]))
