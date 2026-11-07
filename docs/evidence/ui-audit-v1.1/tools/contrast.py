def lum(h):
    h=h.lstrip('#'); r,g,b=[int(h[i:i+2],16)/255 for i in (0,2,4)]
    f=lambda v: v/12.92 if v<=0.03928 else ((v+0.055)/1.055)**2.4
    return 0.2126*f(r)+0.7152*f(g)+0.0722*f(b)
def cr(a,b):
    l1,l2=lum(a),lum(b); hi,lo=max(l1,l2),min(l1,l2); return round((hi+0.05)/(lo+0.05),2)
pairs=[('#8a9bb0','#ffffff','弱化文字 #8a9bb0 / 白'),('#8a9bb0','#f7f9fc','弱化文字 / 浅底'),('#8a9bb0','#e6f4ff','弱化文字 / 浅蓝'),('#5a6b7f','#ffffff','辅助文字 #5a6b7f / 白'),('#5d7894','#ffffff','辅助 #5d7894 / 白'),('#8c8c8c','#ffffff','AntD 次级 rgba(0,0,0,.45)'),('#1677ff','#ffffff','AntD 链接蓝 / 白'),('#1b4a8b','#ffffff','品牌 navy / 白'),('#d48806','#fffbe6','警告字 / 警告底'),('#52c41a','#f6ffed','成功字 / 成功底'),('#0958d9','#e6f4ff','Tag 蓝 / 浅蓝'),('#cf1322','#fff1f0','错误字 / 错误底'),('#ffffff','#0d2b45','侧栏白字 / navy'),('#ffffff','#1b4a8b','主按钮白字 / navy')]
for fg,bg,name in pairs: print(f'{cr(fg,bg):>5}  {name}  ({fg} on {bg})')
