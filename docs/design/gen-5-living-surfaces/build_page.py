"""Builds the static, self-contained archive page of the Connect / Library exploration mockups."""
import math, sys

def shape(r, size=92, n=240):
    pts = []
    for i in range(n):
        t = i / n * 2 * math.pi
        d = r(t) * size
        pts.append(('L' if i else 'M') + f'{math.cos(t)*d:.1f} {math.sin(t)*d:.1f}')
    return ' '.join(pts) + 'Z'

COOKIE = shape(lambda t: 0.92 + 0.08 * math.cos(9 * t))
BURST6 = shape(lambda t: 0.84 + 0.16 * math.cos(6 * t))
CLOVER = shape(lambda t: 0.62 + 0.38 * abs(math.cos(2 * t)) ** 0.6)
BURST = shape(lambda t: 0.86 + 0.14 * math.cos(10 * t))
MORPH = f'{COOKIE};{BURST6};{COOKIE}'

def rings(cx, cy, n, step, seed, max_o, color):
    out = []
    for k in range(1, n + 1):
        base = k * step
        pts = []
        for i in range(121):
            t = i / 120 * 2 * math.pi
            w = 1 + 0.10 * math.sin(3 * t + seed + k * 0.35) + 0.06 * math.sin(5 * t - seed * 1.7 + k * 0.2) + 0.03 * math.sin(8 * t + k)
            r = base * w
            pts.append(('L' if i else 'M') + f'{cx + math.cos(t)*r:.1f} {cy + math.sin(t)*r:.1f}')
        o = max_o * (1 - (k - 1) / (n * 1.3))
        out.append(f'<path d="{" ".join(pts)}Z" fill="none" stroke="{color}" stroke-opacity="{o:.2f}" stroke-width="1.3"/>')
    return ''.join(out)

def big_shape(fill, size=300, off=-110):
    return (f'<svg class="sp" aria-hidden="true" width="{size}" height="{size}" viewBox="-100 -100 200 200" '
            f'style="position:absolute;right:{off}px;top:{off}px"><path d="{COOKIE}" fill="{fill}">'
            f'<animate attributeName="d" dur="9s" repeatCount="indefinite" calcMode="spline" keyTimes="0;0.5;1" '
            f'keySplines="0.4 0 0.2 1;0.4 0 0.2 1" values="{MORPH}"/></path></svg>')

WA = "M0 90 C 70 20 150 10 215 70 S 330 150 390 40 V470 H0 Z"
WB = "M0 50 C 80 110 160 120 225 60 S 320 0 390 80 V470 H0 Z"
WAVE = (f'<svg aria-hidden="true" width="390" height="470" viewBox="0 0 390 470" style="position:absolute;left:0;bottom:0;z-index:-1">'
        f'<path d="{WA}" fill="#2c1f1c"><animate attributeName="d" dur="11s" repeatCount="indefinite" calcMode="spline" '
        f'keyTimes="0;0.5;1" keySplines="0.4 0 0.2 1;0.4 0 0.2 1" values="{WA};{WB};{WA}"/></path></svg>')

LOADER = '<div class="ld" aria-hidden="true"></div>'
FOOT = '<p class="foot">Tauon\'s API has no login or encryption. Only connect on a network you trust.</p>'
HERO = '<h2 class="hero">Bring your<br>library along.</h2><p class="sub">Stream Tauon on your local network.</p>'

def dark(body, extra=''):
    return f'<div class="ph dk">{extra}{body}</div>'

def card(inner, cls='card'):
    return f'<div class="{cls}">{inner}</div>'

SONGS = [('STYX HELIX', 'MYTH &amp; ROID · eYe’s', '4:48', '#7a2c3a'), ('Ruins (feat. Angelika Vee)', 'Breathe Carolina, Angelika Vee', '3:27', '#24445e'),
         ('Ratchet', 'Nippandab', '3:30', '#8a3b2b'), ('Pulsar', 'BL3R', '4:07', '#1f5560'), ('DEMON’S SHOT', 'Aiobahn +81, DEMONDICE', '4:15', '#c2213f'),
         ('Myself', 'Hurshel', '2:53', '#4a3c66')]

def rows(light=False, n=6):
    cls = 'row lt' if light else 'row'
    return ''.join(f'<div class="{cls}"><i style="background:{c}"></i><div><b>{t}</b><span>{a}</span></div><em>{l}</em></div>' for t, a, l, c in SONGS[:n])

NAV_D = '<div class="nav"><span class="on">Library</span><span>Search</span><span>Settings</span></div>'
NAV_L = '<div class="nav lt"><span class="on">Library</span><span>Search</span><span>Settings</span></div>'

def library_dark(title, sub, banner='', snack='', mini=''):
    return dark(f'<div class="lib"><h2 class="lt2">{title}</h2><p class="sub">{sub}</p>{banner}{rows()}</div>'
                f'<div class="dock">{snack}{mini}{NAV_D}</div>')

SNACK = lambda text, action='': f'<div class="snack"><span>{text}</span>{f"<b>{action}</b>" if action else ""}</div>'
MINI = ('<div class="mini"><i></i><div><b>DEMON’S SHOT</b><span>Aiobahn +81, DEMONDICE</span></div>'
        '<span class="pl">▶</span></div>')

reconnect = dark(
    f'<div class="col">{big_shape("#5c3f39")}{WAVE}<h2 class="hero" style="margin-top:auto">Reconnecting…</h2>'
    '<p class="sub">Saved copies play meanwhile.</p>'
    + card(f'<div class="srv">{LOADER}<div><b>Tauon</b><span>192.168.100.69:7814</span></div></div>')
    + '<div class="btn">Play saved copies</div><p class="note">89 copies on this phone</p><div class="tbtn">Use another server</div></div>')

saved = library_dark('Saved copies', '89 copies · offline',
                     banner='<div class="quiet"><span>Tauon isn’t answering. Saved copies still play.</span><b>Retry</b></div>')
back = library_dark('Late-night listening.', 'Streaming from Tauon on your desktop', snack=SNACK('Back on Tauon'))
home_fail = library_dark('Late-night listening.', 'Streaming from Tauon on your desktop', snack=SNACK('Can’t reach Tauon', 'Retry'), mini=MINI)
another = dark('<div class="col" style="padding-top:24px"><div class="back">‹</div><h2 class="lt2" style="margin:12px 8px 0">Another server</h2>'
               + card('<label>Server address</label><div class="field">192.168.100.69:7814</div><div class="btn">Connect</div>')
               + '<p class="gh">On this network</p>' + card('<div class="srv2"><div><b>Tauon Remote</b><span>192.168.100.69:7814</span></div><em>Use</em></div>', 'card sm')
               + FOOT + '</div>')

def first(content):
    return dark(f'<div class="col">{big_shape("#5c3f39")}{WAVE}<h2 class="hero" style="margin-top:auto">Bring your<br>library along.</h2>'
                f'<p class="sub">Stream Tauon on your local network.</p>{content}{FOOT}</div>')

fr_allow = first(card('<b class="t">Allow local network access</b><span class="v">Needed to find Tauon and stream your music on Wi-Fi.</span><div class="btn">Allow</div>'))
fr_look = first(card(f'<div class="srv">{LOADER}<div><b>Looking for Tauon…</b><span>On this Wi-Fi</span></div></div>') + '<div class="tbtn">Enter address</div>')
fr_found = first(card(f'<div class="srv">{LOADER}<div><b>Tauon Remote (DESKTOP-CX1PB7T)</b><span>192.168.100.69:7814</span></div></div>'
                      '<div class="wavy"></div><span class="v">Loading playlists 2 / 4</span><div class="obtn">Cancel</div>'))
fr_none = first(card('<b class="t">No Tauon found</b><span class="v">Turn on remote control in Tauon, then scan again.</span>'
                     '<div class="pair"><div class="tonal">Scan again</div><div class="obtn">Enter address</div></div>'))
fr_addr = first(card('<label>Server address</label><div class="field ph2">192.168.1.10:7814</div><div class="btn">Connect</div>') + '<div class="tbtn">Scan again</div>')

def library_light(header, collapsed=False):
    head = ('<div class="lhead sm"><h2 class="lt2" style="font-size:22px;font-weight:500">Library</h2></div>' if collapsed else
            f'<div class="lhead">{header}<h2 class="greet">Late-night<br>listening.</h2><p class="lsub">Streaming from Tauon on your desktop</p></div>')
    return (f'<div class="ph lp">{head}<div class="chips"><span class="on">Songs</span><span>Albums</span><span>Artists</span><span>Playlists</span></div>'
            f'<div class="lrows">{rows(True, 5)}</div><div class="dock">{NAV_L}</div></div>')

cluster = (f'<svg class="sp" aria-hidden="true" width="190" height="190" viewBox="-100 -100 200 200" style="position:absolute;right:-54px;top:20px"><path d="{COOKIE}" fill="#ffdad5"/></svg>'
           f'<svg class="sp2" aria-hidden="true" width="78" height="78" viewBox="-100 -100 200 200" style="position:absolute;right:118px;top:62px"><path d="{CLOVER}" fill="#f6e1b4"/></svg>'
           f'<svg class="sp3" aria-hidden="true" width="46" height="46" viewBox="-100 -100 200 200" style="position:absolute;right:70px;top:166px"><path d="{BURST}" fill="#8c4e45" fill-opacity="0.85"/></svg>')
lib_today = library_light('')
lib_cluster = library_light(cluster)
lib_big = library_light(big_shape('#ffdad5', 280, -96))
lib_scrolled = library_light('', collapsed=True)

topo_lib = library_light('<svg aria-hidden="true" width="390" height="270" viewBox="0 0 390 270" style="position:absolute;left:0;top:0">'
                         '<defs><linearGradient id="fl" x1="0" y1="0" x2="0" y2="1"><stop offset="0.55" stop-color="#fff"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></linearGradient>'
                         '<mask id="ml"><rect width="390" height="270" fill="url(#fl)"/></mask></defs>'
                         f'<g mask="url(#ml)"><g class="t1" style="transform-origin:330px 30px">{rings(330, 30, 11, 22, 0.6, 0.42, "#8c4e45")}</g></g></svg>')
topo_first = dark(f'<div class="col"><svg aria-hidden="true" width="390" height="844" viewBox="0 0 390 844" style="position:absolute;left:0;top:0;z-index:-1">'
                  f'<g class="t1" style="transform-origin:360px 70px">{rings(360, 70, 14, 24, 1.3, 0.36, "#f8b5a9")}</g>'
                  f'<g class="t2" style="transform-origin:10px 820px">{rings(10, 820, 12, 26, 2.4, 0.22, "#e7bdb6")}</g></svg>'
                  '<h2 class="hero" style="margin-top:auto">Bring your<br>library along.</h2><p class="sub">Stream Tauon on your local network.</p>'
                  + card(f'<div class="srv">{LOADER}<div><b>Looking for Tauon…</b><span>On this Wi-Fi</span></div></div>') + '<div class="tbtn">Enter address</div>' + FOOT + '</div>')

np_now = ('<div class="ph np"><div class="art"></div><h2 class="lt2">DEMON\'S SHOT</h2><p class="sub">Aiobahn +81, DEMONDICE</p>'
          '<div class="err"><span>ERROR_CODE_IO_NETWORK_CONNECTION_FAILED: java.io.IOException: java.util.concurrent.ExecutionException: '
          'java.net.SocketTimeoutException: failed to connect to /192.168.100.69 (port 7814) from /100.76.28.207 (port 60164) after 5000ms</span><b>Retry stream</b></div>'
          '<div class="bar"></div><div class="ctl"><i></i><i class="p"></i><i></i></div></div>')
np_new = ('<div class="ph np"><div class="art"></div><h2 class="lt2">DEMON\'S SHOT</h2><p class="sub">Aiobahn +81, DEMONDICE</p>'
          '<div class="errn"><div class="h"><span class="ic">!</span>Can’t reach Tauon</div><p>Your computer may be asleep. Playback resumes when it’s back.</p>'
          '<div class="acts"><span class="f">Retry</span><span class="tn">Play saved copy</span><span class="tx">Details</span></div></div>'
          '<div class="bar"></div><div class="ctl"><i></i><i class="p"></i><i></i></div></div>')

def fig(screen, cap):
    return f'<figure>{screen}<figcaption>{cap}</figcaption></figure>'

sections = [
    ('Reconnect flow (#928)', 'A saved server that does not answer, such as Tauon’s computer asleep.', [
        fig('<div class="ph shot"><img src="connect-today.png" alt="Muon’s Connect screen on a Pixel 8 today"></div>', 'Today (Pixel 8, canary.2061): the setup screen doubles as the reconnect screen; Saved copies is disabled while connecting.'),
        fig(reconnect, '1 · Reconnecting: Play saved copies is never disabled; the setup form is one tap away.'),
        fig(saved, '2 · Tauon did not answer: saved copies open by themselves, Muon keeps checking.'),
        fig(back, '3 · Tauon answers: the live library returns with a snackbar.'),
        fig(home_fail, '4 · A stream fails at Home: snackbar above the mini player (#927).'),
        fig(another, '5 · Another server: today’s setup form, with Back.')]),
    ('First run', 'No saved server. One step on screen at a time, anchored at the bottom within thumb reach.', [
        fig(fr_allow, '1 · Allow access (Android 17 asks first).'), fig(fr_look, '2 · Looking for Tauon.'),
        fig(fr_found, '3 · Found one: connects without asking.'), fig(fr_none, '4 · None found.'), fig(fr_addr, '5 · Enter address, only when asked for.')]),
    ('Library header (#930)', 'The band above the greeting. The user preferred “One big shape”.', [
        fig(lib_today, 'Today: empty band above the greeting.'), fig(lib_cluster, 'Cluster: cookie, clover and burst turning slowly.'),
        fig(lib_big, 'One big shape (preferred): cropped, turning and morphing, as on Pixel setup.'), fig(lib_scrolled, 'Scrolled: the bar folds and the shapes go with it.')]),
    ('Topographic alternative', 'The same two screens with Muon’s contour lines instead of solid shapes.', [
        fig(topo_lib, 'Library header with contour rings off the top-right corner.'), fig(topo_first, 'First run with two contour fields turning slowly.')]),
    ('Now Playing playback error (#927)', 'The error banner today and as proposed.', [
        fig(np_now, 'Today: the raw exception text.'), fig(np_new, 'Proposed: title, one line, Retry / Play saved copy / Details.')]),
]

CSS = open(sys.argv[1]).read()
body = ''.join(f'<section><h2>{t}</h2><p class="lead">{d}</p><div class="grid">{"".join(figs)}</div></section>' for t, d, figs in sections)
print(f'''<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Muon Gen 5 - Living Surfaces: Connect, first run and Library header</title>
<style>{CSS}</style></head><body>
<header><h1>Gen 5 - Living Surfaces: Connect, first run and Library header</h1>
<p><b>Proposal, not the current app.</b> Direction undecided: solid Material 3 Expressive shapes or Muon’s topographic lines. Motion stops under Reduce motion.</p></header>
{body}
</body></html>''')
