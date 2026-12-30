"""Exercise the released x64 executable in an empty, loopback-only temporary directory."""
import base64
from contextlib import closing
import hashlib
import html
import json
from pathlib import Path
import queue
import secrets
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading

ROOT = Path(__file__).resolve().parents[1]
EXE = Path(sys.argv[1]).resolve() if len(sys.argv)>1 else ROOT/'release'/'TaoDrive.exe'

def check_run(home, port, second=False):
    server = subprocess.Popen([str(home/'TaoDrive.exe'), '--desktop', '--local-test'], cwd=home,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              creationflags=subprocess.CREATE_NO_WINDOW)
    feed = queue.Queue()
    def read():
        for line in server.stdout:
            if line.startswith(b'{'):
                feed.put(json.loads(line))
        feed.put(None)
    threading.Thread(target=read, daemon=True).start()
    def wait(request=None):
        while True:
            msg=feed.get(timeout=36)
            if msg is None:
                raise RuntimeError(server.stderr.read().decode('utf8','replace')[:500])
            assert int(msg['Port'])==port
            snap=msg['Accounts']
            if request is None or snap['Result']['Request']==request:
                return snap
    def command(op,uid='',name=''):
        tag=secrets.token_hex(12)
        payload=json.dumps(dict(Op=op,ID=uid,Name=name,Request=tag),ensure_ascii=False).encode('utf-8')
        server.stdin.write(b'user '+base64.b64encode(payload)+b'\r\n')
        server.stdin.flush()
        result=wait(tag)['Result']
        assert result['OK'],result['Message']
        return result['ID']
    try:
        snap=wait()
        if not second:
            assert len(snap['Users'])==1
            a=command('create',name='家人甲')
            b=command('create',name='家人乙')
            assert a!=b
            for uid in (a,b):
                command('pair',uid)
                root=home/'TaoUsers'/uid
                with closing(sqlite3.connect((root/'Catalog'/'Library.sqlite').as_uri()+'?mode=ro',uri=True)) as db:
                    info=json.loads(db.execute('SELECT profile FROM account').fetchone()[0])
                    assert info['ID']==uid
                page=(root/'Pair.html').read_text(encoding='utf8')
                text=json.loads(html.unescape(page.split('<textarea',1)[1].split('>',1)[1].split('</textarea>',1)[0]))
                assert text['hosts']==['127.0.0.1:'+str(port)] and text['pair'].startswith(uid+'.')
                qrdir=home/'qr'/'TaoVault'
                qrdir.mkdir(parents=True,exist_ok=True)
                shutil.copyfile(root/'Pair.html',qrdir/'Pair.html')
                code=subprocess.check_output(['java','-Dfile.encoding=UTF-8','-cp',str(home)+';'+str(ROOT/'android'/'zxing.jar'),'CheckQR'],
                                             cwd=qrdir.parent,creationflags=subprocess.CREATE_NO_WINDOW,timeout=12)
                assert json.loads(code)==text
            command('disable',a)
            assert not (home/'TaoUsers'/a/'Pair.html').exists()
            print('PASS   local controller, independent SQLite files, QR and pairing text')
        else:
            rows={r['Name']:r for r in snap['Users']}
            assert len(rows)==3 and rows['家人甲']['Disabled'] and not rows['家人乙']['Disabled']
            command('enable',rows['家人甲']['ID'])
            print('PASS   restart, account state and re-enable')
        server.stdin.write(b'stop\r\n')
        server.stdin.flush()
        assert server.wait(timeout=14)==0
    finally:
        if server.poll() is None:
            server.kill()
            server.wait()

if __name__=='__main__':
    with tempfile.TemporaryDirectory(prefix='Tao-controller-') as tmp:
        root=Path(tmp)
        port=None
        for candidate in range(24599,24499,-1):
            try:
                with socket.socket() as s:
                    s.bind(('127.0.0.1',candidate))
                    port=candidate
                    break
            except OSError:
                pass
        assert port
        shutil.copyfile(EXE,root/'TaoDrive.exe')
        (root/'Port.txt').write_text(str(port),encoding='ascii')
        subprocess.run(['javac','-encoding','UTF-8','-cp',str(ROOT/'android'/'zxing.jar'),'-d',tmp,str(ROOT/'CheckQR.java')],
                       check=True,creationflags=subprocess.CREATE_NO_WINDOW)
        check_run(root,port)
        identity=hashlib.sha256((root/'TaoVault'/'identity.pem').read_bytes()).digest()
        check_run(root,port,True)
        assert hashlib.sha256((root/'TaoVault'/'identity.pem').read_bytes()).digest()==identity
