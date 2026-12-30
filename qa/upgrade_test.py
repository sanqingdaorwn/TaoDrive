"""Exercise a real v0.3 -> v0.4 upgrade in a disposable, loopback-only vault."""
import hashlib, http.client, json, os, shutil, ssl, subprocess as sp, tempfile, time, sys
from pathlib import Path
base=Path(__file__).resolve().parents[1]
java=Path(os.environ.get('JAVA_HOME',r'C:\Temp\jmd-jdk17\jdk-17.0.20.1+1'))/'bin'
jar=base/'android/zxing.jar'
old=Path(sys.argv[1]).resolve() if len(sys.argv)>1 else base/'build/v03/TaoDrive.exe'
new=base/'release/TaoDrive.exe'
def sha(data):return hashlib.sha256(data).hexdigest()
def start(exe):
    global p
    p=sp.Popen([str(exe),'--local-test'],stdout=sp.DEVNULL,stderr=sp.DEVNULL)
    for _ in range(100):
        if (vault/'Pair.html').is_file():break
        assert p.poll() is None
        time.sleep(.05)
    assert p.poll() is None
    pem=(vault/'identity.pem').read_text().split('-----BEGIN EC')[0]
    tls=ssl.create_default_context(cadata=pem)
    tls.check_hostname=False
    c=http.client.HTTPSConnection('127.0.0.1',24483,context=tls,timeout=8)
    c.connect()
    assert sha(c.sock.getpeercert(True))==sha(ssl.PEM_cert_to_DER_cert(pem))
    return c
def stop():
    if p and p.poll() is None:p.terminate();p.wait()
def call(path,data=None,method="GET",status=200):
    c.request(method,path,data,{'Authorization':'Bearer '+key})
    r=c.getresponse();body=r.read()
    assert r.status==status,(path,r.status)
    return body
def snapshot():
    return {f.name:(sha(f.read_bytes()),f.stat().st_mtime_ns) for f in [vault/'device',vault/'identity.pem',*archive.iterdir()]}
def audit(want):
    r=sp.run([str(new),'--check-archive',str(vault)],capture_output=True)
    assert (r.returncode==0)==want,r.stdout
with tempfile.TemporaryDirectory(dir=base/'build') as temp:
    os.chdir(temp)
    exe=Path(temp)/'TaoDrive.exe'
    vault=Path(temp)/'TaoVault'
    archive=vault/'Archive'
    sp.run([java/'javac.exe','-cp',jar,'-d','.',base/'CheckQR.java'],check=True)
    shutil.copyfile(old,exe)
    p=None
    try:
        c=start(exe)
        qr=json.loads(sp.check_output([java/'java.exe','-cp','.;'+str(jar),'CheckQR']))
        key=qr['pair']
        key=json.loads(call('/pair',b'','POST'))['key']
        assets={}
        root=Path(sp.check_output(['go','env','GOROOT'],text=True).strip())/'src/image/testdata'
        for name in ['video-001.jpeg','video-001.png','video-001.gif']:
            data=(root/name).read_bytes()
            id=sha(data)
            assets[id]=data
            call('/upload?id='+id+'&name='+name+'&size='+str(len(data))+'&offset=0',data,'PUT')
        call('/upload?id='+sha(b'unfinished')+'&size=10&name=x&offset=0',b'un','PUT')
        original=call('/list')
        c.close();stop()
        before=snapshot()
        audit(True);assert before==snapshot()
        exe.rename('TaoDrive-previous.exe');shutil.copyfile(new,exe)
        c=start(exe)
        assert call('/list')==original
        catalog=json.loads(call('/list?catalog=1'))
        assert len(catalog['Items'])==len(assets)
        src=[dict(ID=id,Media='photo',Folder='DCIM/Camera',Captured=1690000000000) for id in assets]
        assert json.loads(call('/sources',json.dumps(src).encode(),'POST'))['stored']==len(assets)
        for __ in range(40):
            catalog=json.loads(call('/list?catalog=1'))
            if not catalog['Pending']:break
            time.sleep(.05)
        assert not catalog['Pending'] and all(x['Folders']==['DCIM/Camera'] for x in catalog['Items'])
        notAuth=key;key='no';call('/thumb?id='+id,status=401);key=notAuth
        for id,data in assets.items():
            thumb=call('/thumb?id='+id)
            assert thumb[:2]==b'\xff\xd8' and thumb==call('/thumb?id='+id)
            assert call('/file?id='+id)==data
            assert json.loads(call('/verify?id='+id))['verified']==id
        assert snapshot()==before
        c.close();stop()
        audit(True);assert before==snapshot()
        c=start(Path(temp)/'TaoDrive-previous.exe')
        assert call('/list')==original and before==snapshot()
        c.close();stop()
        # Intentionally corrupt only our temporary fixture.
        (archive/(id+'.data')).write_bytes(bytes(len(data)))
        audit(False)
        print("PASS old login / old files / partial upload / pinned upgrade / thumbnail cache / unchanged bytes and times / rollback / corruption detection")
    finally:
        stop()
        os.chdir(base)
