fa=str.maketrans('0123456789','۰۱۲۳۴۵۶۷۸۹')
# (flag, city, ip, plays, ping or None, current)
S=[('🇩🇪','فرانکفورت','162.62.222.234',9,68,True),
   ('🇩🇪','فرانکفورت','43.131.56.61',7,65,False),
   ('🇩🇪','فرانکفورت','43.131.16.59',5,71,False),
   ('🇩🇪','فرانکفورت','161.120.214.133',4,64,False),
   ('🇬🇧','لندن','193.118.33.38',4,91,False),
   ('🇩🇪','فرانکفورت','43.157.58.79',3,None,False),
   ('🇩🇪','فرانکفورت','43.131.45.14',3,75,False),
   ('🇬🇧','لندن','98.98.143.150',2,87,False),
   ('🇺🇸','شیکاگو','98.98.97.26',2,190,False),
   ('🇨🇦','تورنتو','128.1.253.198',1,203,False)]
def cls(p):
    if p is None: return 'x'
    return 'g' if p<80 else ('y' if p<=120 else 'r')
def row(s,compact=False):
    f,c,ip,n,p,cur=s; k=cls(p)
    pv=f'{str(p).translate(fa)}<small>ms</small>' if p is not None else '—'
    return f'''<div class="rw{' cur' if cur else ''}"><span class=fl>{f}</span><div class=nm><b>{c}</b><div><span class=ltr>{ip}</span><i>{str(n).translate(fa)} بار</i></div></div><span class="pp t{k}">{pv}</span><span class="d {k}"></span></div>'''
REF='<svg viewBox="0 0 24 24" width=12 height=12><path d="M17.65 6.35A8 8 0 1 0 20 12h-2.1a6 6 0 1 1-1.6-5.2L13 11h7V4l-2.35 2.35z" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>'
def head(t,on=True,extra=''):
    return f'<div class=wh><b class=ltr>CodRadar</b>{extra}<span class=rf>{REF}{t}</span><div class="tog{"" if on else " off"}"></div></div>'
css='''<link rel=stylesheet href=glass.css><style>
body{width:940px}
.row2{display:flex;gap:40px;justify-content:center}
.ph{padding:16px 18px 0}
.sbar{display:flex;justify-content:space-between;font-size:13px;color:#ddd;padding:0 8px}
.clock{text-align:center;margin-top:30px;font-size:60px;font-weight:bold;line-height:1}
.date{text-align:center;font-size:14px;color:#dfe3ea;margin-top:6px}
.w{padding:12px 12px 10px;position:relative;overflow:hidden}
.L{height:354px;margin-top:26px}
.C{height:168px;margin-top:26px}
.wh{display:flex;align-items:center;gap:8px;padding:0 4px 8px}
.wh b{font-size:14.5px;flex:1;text-align:right}
.rf{display:flex;align-items:center;gap:4px;font-size:11px;color:var(--ink2)}
.list{height:288px;overflow:hidden;position:relative;-webkit-mask-image:linear-gradient(180deg,#000 82%,transparent);mask-image:linear-gradient(180deg,#000 82%,transparent)}
.rw{display:flex;align-items:center;height:40px;padding:0 8px;border-radius:14px;border:1px solid transparent}
.rw+.rw{margin-top:2px}
.rw.cur{background:rgba(62,230,168,.09);border-color:rgba(62,230,168,.22)}
.rw .fl{font-size:18px;line-height:1;margin-left:9px}
.rw .nm{flex:1;min-width:0;line-height:1.15}
.rw .nm b{font-size:13px}
.rw .nm div{font-size:10px;color:var(--ink3);display:flex;gap:7px;margin-top:1px}
.rw .nm i{font-style:normal;color:var(--ink2)}
.pp{font-size:15px;font-weight:bold;min-width:50px;text-align:left}
.pp small{font-size:9.5px;font-weight:normal;margin-right:2px;opacity:.75}
.tg,.pp.tg{color:var(--mint)}.pp.ty{color:var(--amber)}.pp.tr{color:var(--rose)}.pp.tx{color:var(--grey)}
.rw .d{margin-right:8px;flex:none}
.d.g{box-shadow:0 0 6px rgba(62,230,168,.7)}
.sc{position:absolute;left:5px;top:56px;width:3px;height:120px;border-radius:2px;background:rgba(255,255,255,.07)}
.sc i{display:block;height:70px;border-radius:2px;background:rgba(255,255,255,.25)}
.C .rw{height:34px}
.C .rw .nm{display:flex;align-items:baseline;gap:8px}
.C .rw .nm div{margin:0}
.more{font-size:11px;padding:2px 9px}
.icons{display:grid;grid-template-columns:repeat(4,1fr);gap:18px 0;margin-top:26px;justify-items:center}
.ic{width:56px;height:56px;border-radius:18px;background:rgba(255,255,255,.12);border:1px solid rgba(255,255,255,.08)}
.dock{position:absolute;bottom:14px;left:14px;right:14px;height:80px;border-radius:30px;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.08);backdrop-filter:blur(20px);display:flex;justify-content:space-around;align-items:center}
</style>'''
def phone(widget,t):
    return f'''<div><div class=ph><div class=aur></div>
<div class=sbar><span>{t}</span><span class=ltr>4G ▮▮▮ 82%</span></div>
<div class=clock>{t}</div><div class=date>پنجشنبه ۲۶ آذر</div>
{widget}
<div class=icons>{'<div class=ic></div>'*(4 if 'L' in widget[:20] else 12)}</div>
<div class=dock>{'<div class=ic></div>'*4}</div>
</div>'''
L=f'<div class="w L">{head("۱۸:۱۲")}<div class=list>{"".join(row(s) for s in S)}</div><div class=sc><i></i></div></div>'
C=f'<div class="w C">{head("۱۸:۱۲",True,"<span class=\"pill p-n more ltr\">+۷</span>")}{"".join(row(s,True) for s in S[:3])}</div>'
html=css+'<div class=hd><b class=ltr>CodRadar · ویجت</b><span>پیش‌نمایش طراحی · نسخهٔ ۲</span></div><div class=row2>'
html+=phone(L,'۱۸:۱۲')+'<div class=cap>بزرگ ۴×۴ · لیست اسکرولی</div></div>'
html+=phone(C,'۱۸:۱۲')+'<div class=cap>کوچک ۴×۲</div></div></div>'
open('widgets.html','w').write(html)
