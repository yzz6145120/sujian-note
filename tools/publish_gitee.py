#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把个人主页（site/）与素笺源码（当前仓库）发布到 Gitee。

用法：
    GITEE_TOKEN=<私人令牌> python tools/publish_gitee.py [选项]

选项：
    --site-only          只发布个人主页
    --app-only           只发布素笺源码仓库
    --app-repo NAME      源码仓库名（默认 sujian-note）
    --app-private        源码仓库设为私有（默认公开）
    --skip-og            跳过重新渲染分享封面
    --no-push            仅本地准备（替换占位符 + 提交），不调用 API / 推送
    --open-pages         发布后打开 Gitee Pages 设置页（需手动点「启动」）

令牌读取顺序：--token 参数 > 环境变量 GITEE_TOKEN > tools/dl/gitee_token.txt
需要的令牌权限：projects（创建仓库、推送 HTTPS）。
"""
import argparse
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SITE = os.path.join(ROOT, 'site')
WORK = os.path.join(ROOT, 'tools')
EDGE_CANDIDATES = [
    r'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe',
    r'C:\Program Files\Microsoft\Edge\Application\msedge.exe',
]
API = 'https://gitee.com/api/v5'

# 不走系统代理会更稳（本机代理环境变量时有时无）
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def log(*a):
    print(*a, flush=True)


def read_token(args):
    if args.token:
        return args.token.strip()
    if os.environ.get('GITEE_TOKEN'):
        return os.environ['GITEE_TOKEN'].strip()
    p = os.path.join(WORK, 'dl', 'gitee_token.txt')
    if os.path.isfile(p):
        return open(p, encoding='utf-8').read().strip()
    return ''


def api(method, path, token, params=None, form=None, try_proxy=False):
    """调用 Gitee OpenAPI，返回 (status, body)。"""
    q = {'access_token': token}
    if params:
        q.update(params)
    url = API + path + '?' + urllib.parse.urlencode(q)
    data = urllib.parse.urlencode(form).encode('utf-8') if form is not None else None
    headers = {'Accept': 'application/json', 'User-Agent': 'sujian-gitee-publisher'}
    if data is not None:
        headers['Content-Type'] = 'application/x-www-form-urlencoded'
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    opener = urllib.request.build_opener() if try_proxy else OPENER
    try:
        with opener.open(req, timeout=40) as r:
            txt = r.read().decode('utf-8', 'replace')
            try:
                return r.status, json.loads(txt) if txt.strip() else None
            except Exception:
                return r.status, txt
    except urllib.error.HTTPError as e:
        txt = e.read().decode('utf-8', 'replace')
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, txt
    except Exception as e:
        return 0, '%s: %s' % (type(e).__name__, e)


def run(cmd, cwd, mask=None, env_extra=None, timeout=180):
    env = dict(os.environ)
    env['GIT_TERMINAL_PROMPT'] = '0'
    if env_extra:
        env.update(env_extra)
    p = subprocess.run(cmd, cwd=cwd, env=env, capture_output=True, text=True,
                       encoding='utf-8', errors='replace', timeout=timeout)
    out = ((p.stdout or '') + (p.stderr or '')).strip()
    if mask:
        out = out.replace(mask, '***')
    return p.returncode, out


def git_push(url, branch, cwd, token):
    """推送当前 HEAD 到远端 master（Gitee Pages 默认分支），失败时再试直连。"""
    refspec = '%s:refs/heads/master' % branch
    for env_extra in (None, {'HTTP_PROXY': '', 'HTTPS_PROXY': '', 'ALL_PROXY': '',
                             'http_proxy': '', 'https_proxy': '', 'all_proxy': ''}):
        cmd = ['git']
        if env_extra is not None:
            cmd += ['-c', 'http.proxy=', '-c', 'https.proxy=']
        cmd += ['push', url, refspec]
        code, out = run(cmd, cwd, mask=token, env_extra=env_extra)
        if code == 0:
            return True, out
        log('  push attempt failed:', out[-400:])
    return False, out


def ensure_repo(token, owner, name, description, homepage, private):
    """创建仓库；已存在则确认归属当前账号。返回 (ok, repo_dict_or_msg)。"""
    code, r = api('POST', '/user/repos', token, form={
        'name': name,
        'description': description,
        'homepage': homepage,
        'private': 'true' if private else 'false',
        'auto_init': 'false',
        'has_issues': 'false',
        'has_wiki': 'false',
        'can_comment': 'false',
    })
    if code in (200, 201):
        return True, r if isinstance(r, dict) else {}
    # 已存在（或名称冲突）→ 查一下是不是自己的仓库
    c2, r2 = api('GET', '/repos/%s/%s' % (owner, name), token)
    if c2 == 200 and isinstance(r2, dict):
        ns = r2.get('namespace') or {}
        perm = r2.get('permission') or {}
        if ns.get('path') == owner and (not perm or perm.get('admin') or perm.get('push')):
            return True, r2
    return False, 'create failed (%s): %s | lookup (%s): %s' % (code, str(r)[:200], c2, str(r2)[:200])



def make_public(token, owner, repo):
    """尝试把仓库改为公开。Gitee 低安全评级账号会被拦截，返回 (ok, message)。"""
    code, r = api('PATCH', '/repos/%s/%s' % (owner, repo), token,
                  form={'name': repo, 'private': 'false'})
    if code == 200 and isinstance(r, dict) and not r.get('private'):
        return True, ''
    if isinstance(r, dict):
        err = r.get('error') or r.get('message') or r
        msg = err if isinstance(err, str) else json.dumps(err, ensure_ascii=False)
    else:
        msg = str(r)
    return False, '(%s) %s' % (code, msg[:300])


def find_edge():
    for p in EDGE_CANDIDATES:
        if os.path.isfile(p):
            return p
    return None


def make_og(name):
    """渲染 1200x630 分享封面 og-cover.jpg。"""
    try:
        from PIL import Image
    except Exception as e:
        log('  og skipped (PIL missing):', e)
        return False
    edge = find_edge()
    tpl_p = os.path.join(WORK, 'og_template.html')
    if not edge or not os.path.isfile(tpl_p):
        log('  og skipped (edge/template missing)')
        return False
    tpl = open(tpl_p, encoding='utf-8').read()
    shot = 'file:///' + os.path.join(SITE, 'assets', 'img', 'shot-editor.jpg').replace('\\', '/')
    html = tpl.replace('{{NAME}}', name).replace('__SHOT__', shot)
    tmp = os.path.join(WORK, 'dl')
    os.makedirs(tmp, exist_ok=True)
    src = os.path.join(tmp, 'og_render.html')
    raw = os.path.join(tmp, 'og_render.png')
    open(src, 'w', encoding='utf-8').write(html)
    if os.path.exists(raw):
        os.remove(raw)
    subprocess.run([
        edge, '--headless=new', '--disable-gpu', '--hide-scrollbars',
        '--force-device-scale-factor=2',
        '--screenshot=' + raw, '--window-size=1200,630',
        'file:///' + src.replace('\\', '/'),
    ], capture_output=True, timeout=120)
    if not os.path.exists(raw):
        log('  og render failed')
        return False
    dst = os.path.join(SITE, 'assets', 'img', 'og-cover.jpg')
    Image.open(raw).convert('RGB').resize((1200, 630), Image.LANCZOS).save(
        dst, quality=88, optimize=True, progressive=True)
    log('  og ->', os.path.relpath(dst, ROOT))
    return True


def fill_site(login, name, base):
    """替换 site/ 下的占位符（{{USER}} {{NAME}} {{BASE}}）。已替换过的文件不动。"""
    exts = ('.html', '.md', '.txt', '.xml', '.webmanifest')
    n = 0
    for dp, dns, fns in os.walk(SITE):
        dns[:] = [d for d in dns if d != '.git']
        for fn in fns:
            if not fn.endswith(exts):
                continue
            p = os.path.join(dp, fn)
            s = open(p, encoding='utf-8').read()
            s2 = (s.replace('{{NAME}}', name).replace('{{USER}}', login)
                   .replace('{{BASE}}', base))
            if s2 != s:
                open(p, 'w', encoding='utf-8', newline='\n').write(s2)
                n += 1
    return n


def publish_site(token, me, args):
    login = me['login']
    name = (me.get('name') or '').strip() or login
    repo = login  # 仓库名与用户名一致 → https://<login>.gitee.io/
    base = 'https://%s.gitee.io/' % login
    log('== 个人主页 ==')
    log('  user: %s | name: %s | repo: %s' % (login, name, repo))
    log('  base:', base)

    n = fill_site(login, name, base)
    log('  placeholders filled in %d files' % n)
    if not args.skip_og and not os.path.isfile(os.path.join(SITE, 'assets', 'img', 'og-cover.jpg')):
        make_og(name)
    elif args.skip_og:
        log('  og skipped')

    # git 提交
    if not os.path.isdir(os.path.join(SITE, '.git')):
        run(['git', 'init'], SITE)
        run(['git', 'checkout', '-b', 'main'], SITE)
    run(['git', 'config', 'user.name', name], SITE)
    run(['git', 'config', 'user.email', '%s@users.noreply.gitee.com' % login], SITE)
    run(['git', 'config', 'core.quotepath', 'false'], SITE)
    run(['git', 'add', '-A'], SITE)
    code, out = run(['git', 'status', '--porcelain'], SITE)
    if out.strip():
        c, o = run(['git', 'commit', '-m', 'feat: 素笺水墨风个人主页（Gitee Pages）'], SITE)
        log('  commit:', o.splitlines()[0] if o else c)
    else:
        log('  nothing to commit')

    if args.no_push:
        log('  --no-push, stop before remote')
        return True

    ok, info = ensure_repo(token, login, repo, '个人主页 · 素笺水墨风 · 纯静态 Gitee Pages', base, False)
    if not ok:
        log('  repo error:', info)
        return False
    log('  repo ready:', 'https://gitee.com/%s/%s' % (login, repo))
    if isinstance(info, dict) and info.get('private'):
        pok, pmsg = make_public(token, login, repo)
        log('  set public:', 'ok' if pok else 'BLOCKED ' + pmsg)

    enc = urllib.parse.quote(token, safe='')
    url = 'https://%s:%s@gitee.com/%s/%s.git' % (login, enc, login, repo)
    ok, out = git_push(url, 'main', SITE, token)
    log('  push:', 'ok' if ok else 'FAILED')
    if not ok:
        log(out[-600:])
        return False
    clean = 'https://gitee.com/%s/%s.git' % (login, repo)
    c, _ = run(['git', 'remote', 'get-url', 'origin'], SITE)
    if c == 0:
        run(['git', 'remote', 'set-url', 'origin', clean], SITE)
    else:
        run(['git', 'remote', 'add', 'origin', clean], SITE)

    # 尝试通过 API 开启 Pages（多数个人版账号需在网页点「启动」）
    c, r = api('POST', '/repos/%s/%s/pages' % (login, repo), token,
               form={'branch': 'master', 'directory': '/'})
    log('  pages api:', c, str(r)[:160])

    if args.open_pages:
        pages_url = 'https://gitee.com/%s/%s/pages' % (login, repo)
        log('  open:', pages_url)
        try:
            if os.name == 'nt':
                os.startfile(pages_url)
            else:
                subprocess.Popen(['xdg-open', pages_url])
        except Exception as e:
            log('  open failed:', e)

    # 探测线上
    for i in range(10):
        time.sleep(5)
        try:
            req = urllib.request.Request(base, headers={'User-Agent': 'Mozilla/5.0'})
            with OPENER.open(req, timeout=15) as r:
                body = r.read(6000).decode('utf-8', 'replace')
            hit = ('\u7d20\u7b3a' in body) or (login in body)
            log('  probe %s -> HTTP %s %s' % (base, r.status, 'LIVE' if hit else 'not-ready'))
            if r.status == 200 and hit:
                return True
        except Exception as e:
            log('  probe:', type(e).__name__)
    return True


def publish_app(token, me, args):
    login = me['login']
    name = (me.get('name') or '').strip() or login
    repo = args.app_repo
    log('== 素笺源码 ==')
    log('  repo: %s/%s private=%s' % (login, repo, args.app_private))

    branch = run(['git', 'branch', '--show-current'], ROOT)[1].strip() or 'main'
    code, st = run(['git', 'status', '--porcelain'], ROOT)
    if st.strip():
        log('  WARNING: working tree has uncommitted changes, pushing committed HEAD only')
        log('  ', st[:300])

    if args.no_push:
        log('  --no-push, stop before remote')
        return True

    ok, info = ensure_repo(token, login, repo, '素笺 · 为 OPPO Pad Mini 打造的原生手写笔记 App（纯 Java，零第三方依赖）',
                           'https://gitee.com/%s' % login, args.app_private)
    if not ok:
        log('  repo error:', info)
        return False
    log('  repo ready:', 'https://gitee.com/%s/%s' % (login, repo))
    if not args.app_private and isinstance(info, dict) and info.get('private'):
        pok, pmsg = make_public(token, login, repo)
        log('  set public:', 'ok' if pok else 'BLOCKED ' + pmsg)

    enc = urllib.parse.quote(token, safe='')
    url = 'https://%s:%s@gitee.com/%s/%s.git' % (login, enc, login, repo)
    ok, out = git_push(url, branch, ROOT, token)
    log('  push:', 'ok' if ok else 'FAILED')
    if not ok:
        log(out[-600:])
        return False
    clean = 'https://gitee.com/%s/%s.git' % (login, repo)
    c, _ = run(['git', 'remote', 'get-url', 'origin'], ROOT)
    if c == 0:
        run(['git', 'remote', 'set-url', 'origin', clean], ROOT)
    else:
        run(['git', 'remote', 'add', 'origin', clean], ROOT)
    log('  repo url: https://gitee.com/%s/%s' % (login, repo))
    return True


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--token', default='')
    ap.add_argument('--site-only', action='store_true')
    ap.add_argument('--app-only', action='store_true')
    ap.add_argument('--app-repo', default='sujian-note')
    ap.add_argument('--app-private', action='store_true')
    ap.add_argument('--skip-og', action='store_true')
    ap.add_argument('--no-push', action='store_true')
    ap.add_argument('--open-pages', action='store_true')
    args = ap.parse_args()

    token = read_token(args)
    if not token and not args.no_push:
        log('缺少 Gitee 令牌：请设置 GITEE_TOKEN 或写入 tools/dl/gitee_token.txt')
        sys.exit(2)

    me = {'login': 'preview', 'name': 'preview'}
    if token:
        code, me = api('GET', '/user', token)
        if code != 200 or not isinstance(me, dict) or 'login' not in me:
            log('令牌校验失败 (%s): %s' % (code, str(me)[:200]))
            sys.exit(3)
        log('Gitee 账号:', me['login'], '|', me.get('name'))

    ok = True
    if not args.app_only:
        ok = publish_site(token, me, args) and ok
    if not args.site_only:
        ok = publish_app(token, me, args) and ok
    log('DONE' if ok else 'FINISHED WITH ERRORS')


if __name__ == '__main__':
    main()
