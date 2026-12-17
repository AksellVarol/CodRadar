NAV_IC={
 'live':'<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3.2" fill="currentColor"/><circle cx="12" cy="12" r="7.5" fill="none" stroke="currentColor" stroke-width="1.8" opacity=".55"/></svg>',
 'srv':'<svg viewBox="0 0 24 24"><path d="M4,4 H20 V10 H4 Z M4,14 H20 V20 H4 Z M7,7 H7.5 M7,17 H7.5" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/></svg>',
 'hist':'<svg viewBox="0 0 24 24"><path d="M4,20 V14 H8 V20 Z M10,20 V10 H14 V20 Z M16,20 V4 H20 V20 Z" fill="currentColor"/></svg>'}
def nav(on):
    items=[('live','زنده'),('srv','سرورها'),('hist','تاریخچه')]
    return '<div class=nav>'+''.join(f'<span{" class=on" if k==on else ""}>{NAV_IC[k]}{t}</span>' for k,t in items)+'</div>'
css='''<link rel=stylesheet href=glass.css><style>
body{width:1340px}
.row3{display:flex;gap:35px;justify-content:center}
.ph{padding:30px 18px 0}
.ttl{font-size:29px;font-weight:bold;letter-spacing:-.3px}
.st{display:flex;justify-content:space-between;align-items:center}
.big{width:176px;height:176px;border-radius:50%;margin:30px auto 0;display:flex;flex-direction:column;align-items:center;justify-content:center;
 border:1.5px solid rgba(62,230,168,.55);background:radial-gradient(circle,rgba(62,230,168,.20),rgba(255,255,255,.04) 70%);
 backdrop-filter:blur(18px);box-shadow:0 0 0 12px rgba(62,230,168,.06),0 0 60px rgba(15,214,160,.28),inset 0 1px 0 rgba(255,255,255,.12)}
.big .sq{width:32px;height:32px;border-radius:9px;background:var(--mint)}
.big span{margin-top:12px;font-size:17px;font-weight:bold;color:var(--mint)}
.hint{text-align:center;font-size:12px;color:var(--ink2);margin-top:16px}
.loc{display:flex;align-items:center;gap:10px;font-size:21px;font-weight:bold}
.fl{font-size:24px;line-height:1}
.ip{font-size:11px;color:var(--ink3);margin-top:2px;font-weight:normal}
.ping{display:flex;align-items:flex-end;justify-content:space-between;margin-top:14px}
.pv{font-size:46px;font-weight:bold;color:var(--mint);line-height:1;letter-spacing:-1px}
.pv small{font-size:15px;color:#9ff0cf;margin-right:4px;letter-spacing:0}
.stats{display:flex;gap:8px;margin-top:14px}
.sb{flex:1;padding:9px 10px;text-align:center}
.sb b{display:block;font-size:16px}.sb span{font-size:11px;color:var(--ink3)}
.sum{display:flex;gap:8px;margin-top:16px}
.sum .sb{border-radius:22px;padding:11px 10px}
.lr{display:flex;align-items:center;padding:11px 0;border-bottom:1px solid rgba(255,255,255,.07)}.lr:last-child{border:0;padding-bottom:2px}
.lr .fl{font-size:22px;margin-left:12px}
.lr .nm{flex:1}.lr .nm b{font-size:15px}.lr .nm div{font-size:11px;color:var(--ink3);margin-top:1px}
.lr .pg{text-align:left;font-size:15px;font-weight:bold}.lr .pg div{font-size:10.5px;color:var(--ink3);font-weight:normal}
.new{font-size:10px;padding:2px 8px;margin-right:9px;font-weight:normal;vertical-align:2px}
.mute{color:#5d6472}
.day{font-size:12px;color:var(--ink2);margin:18px 6px 8px}
.hr{display:flex;align-items:center;padding:12px 0;border-bottom:1px solid rgba(255,255,255,.07)}.hr:last-child{border:0;padding-bottom:4px}
.tm{width:52px;font-size:15px;font-weight:bold;color:#d7dce6}
.hr .fl{font-size:20px;margin-left:10px}
.hr .nm{flex:1}.hr .nm b{font-size:14.5px}.hr .nm div{font-size:11px;color:var(--ink3)}
.tag{font-size:11px;padding:3px 9px}
.hp{width:58px;text-align:left;font-size:14px;font-weight:bold}
</style>'''
live=f'''<div><div class=ph><div class=aur></div>
<div class=st><div class=ttl>زنده</div><span class="pill p-ok"><span class="d g" style="margin-left:7px"></span>در حال ضبط</span></div>
<div class=big><div class=sq></div><span>توقف</span></div>
<div class=hint>قبل از مسابقه روشن کن</div>
<div class=card style="margin-top:26px">
<div class=st><span class=k>سرور مسابقه</span><span class="pill p-n" style="font-size:11.5px">مولتی‌پلیر</span></div>
<div class=loc style="margin-top:8px"><span class=fl>🇩🇪</span><div>فرانکفورت<div class="ip ltr" style="text-align:right">162.62.222.234 : 7867</div></div></div>
<div class=ping><div class=pv>۶۸<small>ms</small></div>
<svg width="170" height="46" viewBox="0 0 170 46"><defs><linearGradient id=g1 x1=0 y1=0 x2=0 y2=1><stop offset=0 stop-color="#3EE6A8" stop-opacity=".35"/><stop offset=1 stop-color="#3EE6A8" stop-opacity="0"/></linearGradient></defs>
<path d="M0 30 L12 28 L24 31 L36 27 L48 29 L60 26 L72 30 L84 6 L92 29 L104 27 L116 30 L128 28 L140 31 L152 27 L170 29 L170 46 L0 46Z" fill="url(#g1)"/>
<path d="M0 30 L12 28 L24 31 L36 27 L48 29 L60 26 L72 30 L84 6 L92 29 L104 27 L116 30 L128 28 L140 31 L152 27 L170 29" fill="none" stroke="#3EE6A8" stroke-width="2"/>
<circle cx="84" cy="6" r="3.5" fill="#FF6B81"/></svg></div>
<div class=stats>
<div class="sb inset"><b class=tr>۱</b><span>قطعی · ۴۰ ثانیه</span></div>
<div class="sb inset"><b class=ty>۲</b><span>لگ</span></div>
<div class="sb inset"><b>۶:۱۲</b><span>زمان</span></div>
</div></div>
{nav('live')}
</div><div class=cap>۱ · زنده</div></div>'''
def lr(f,n,sub,p,avg,c,new=False):
    nw='<span class="pill p-w new">جدید</span>' if new else ''
    pg=f'<div class="pg {c}">{p}<div>میانگین {avg}</div></div>' if avg else f'<div class="pg mute">—</div>'
    return f'<div class=lr><span class=fl>{f}</span><div class=nm><b>{n}</b>{nw}<div>{sub}</div></div>{pg}</div>'
srv=f'''<div><div class=ph><div class=aur></div>
<div class=ttl>سرورها</div>
<div class=sum>
<div class="sb card" style="margin:0"><b>۱۲۲</b><span>سرور</span></div>
<div class="sb card" style="margin:0"><b>۲۰</b><span>شهر</span></div>
<div class="sb card" style="margin:0"><b class=tg>۱۰</b><span>بازی</span></div>
</div>
<div class=card><div class=k>بازی کرده‌ای</div>
{lr('🇩🇪','فرانکفورت','۱۴ سرور · ۶ بازی','۶۰','۶۸','tg',True)}
{lr('🇬🇧','لندن','۶ سرور · ۲ بازی','۶۸','۷۵','tg')}
{lr('🇺🇸','شیکاگو','۷ سرور · ۱ بازی','۱۰۰','۱۰۵','ty')}
{lr('🇨🇦','تورنتو','۴ سرور · ۱ بازی','۱۴۰','۱۵۰','tr')}
</div>
<div class=card><div class=k>بقیه · ۱۶ شهر</div>
{lr('🇦🇪','دبی','۸ سرور','','','')}
{lr('🇯🇵','توکیو','۵ سرور','','','')}
{lr('🇧🇷','سائوپائولو','۷ سرور','','','')}
</div>
{nav('srv')}
</div><div class=cap>۲ · سرورها</div></div>'''
def hr(t,f,n,ip,tag,tc,hp,hc=''):
    return f'<div class=hr><span class=tm>{t}</span><span class=fl>{f}</span><div class=nm><b>{n}</b><div class=ltr style="text-align:right">{ip}</div></div><span class="pill tag {tc}">{tag}</span><span class="hp {hc}">{hp}</span></div>'
hist=f'''<div><div class=ph><div class=aur></div>
<div class=ttl>تاریخچه</div>
<div class=day>امروز · ۲۶ آذر</div>
<div class=card style="margin-top:0">
{hr('۱۸:۱۰','🇩🇪','فرانکفورت','162.62.222.234','قطعی ۱ · برگشت','p-w','۶۸')}
{hr('۱۸:۰۳','🇩🇪','فرانکفورت','43.131.56.61','سالم','p-ok','۶۵')}
{hr('۱۷:۵۶','🇩🇪','فرانکفورت','161.120.214.133','سالم','p-ok','۶۰–۷۰','tg')}
{hr('۰۰:۳۳','🇩🇪','فرانکفورت','43.131.45.14','قطع شد','p-r','—')}
</div>
<div class=day>دیروز · ۲۵ آذر</div>
<div class=card style="margin-top:0">
{hr('۱۹:۵۰','🇬🇧','لندن','193.118.33.38','قطعی ۹','p-r','۷۵')}
{hr('۱۸:۱۶','🇺🇸','شیکاگو','98.98.97.26','قطعی ۳','p-w','۱۰۰','ty')}
</div>
{nav('hist')}
</div><div class=cap>۳ · تاریخچه</div></div>'''
open('codradar.html','w').write(css+'<div class=hd><b class=ltr>CodRadar</b><span>پیش‌نمایش طراحی · نسخهٔ ۲ · شیشه‌ای</span></div><div class=row3>'+live+srv+hist+'</div>')
