"""Isolated, local HTTPS protocol comparison, no phone or LAN emulation."""
from pathlib import Path
import os, subprocess as sp, tempfile, hashlib, ssl, http.client, json, time, statistics, secrets, shutil, sys
base=Path(__file__).resolve().parents[1]
old=Path(sys.argv[1]).resolve() if len(sys.argv)>1 else base/'build/v03/TaoDrive.exe'
new=base/'release/TaoDrive.exe'
def measure(exe,name):
    with tempfile.TemporaryDirectory(dir=base/'build') as test:
        prog=Path(test)/'TaoDrive.exe'
        shutil.copy2(exe,prog)
        vault=prog.parent/'TaoVault'
        child=sp.Popen([str(prog),'--local-test'],stdout=sp.DEVNULL,stderr=sp.DEVNULL)
        try:
            for _ in range(150):
                if (vault/'Pair.html').is_file(): break
                time.sleep(.025)
            assert child.poll() is None
            key=secrets.token_hex(32)
            (vault/'device').write_text(hashlib.sha256(key.encode()).hexdigest())
            cert=(vault/'identity.pem').read_text().split('-----BEGIN EC')[0]
            tls=ssl.create_default_context(cadata=cert);tls.check_hostname=False
            c=http.client.HTTPSConnection('127.0.0.1',24483,context=tls,timeout=60)
            c.connect();assert c.sock.getpeercert(True)==ssl.PEM_cert_to_DER_cert(cert)
            def call(method,url,body=None,span=None):
                h={'Authorization':'Bearer '+key}
                if span:h['Range']=span
                c.request(method,url,body,h)
                r=c.getresponse();b=r.read()
                assert r.status in (200,206),r.status
                return b
            ups=[];downs=[]
            for i in range(3):
                buf=bytes([i+1])*134217728
                ident=hashlib.sha256(buf).hexdigest()
                u='/upload?name=speed.mp4&size='+str(len(buf))+'&id='+ident
                reply=json.loads(call('GET',u))
                segment=reply.get('streamMax',2<<20)
                start=time.perf_counter()
                for j in range(0,len(buf),segment):
                    reply=json.loads(call('PUT',u+'&offset='+str(j),memoryview(buf)[j:j+segment]))
                assert reply['done'] and reply['offset']==len(buf)
                ups.append(len(buf)/1e6/(time.perf_counter()-start))
                out=hashlib.sha256()
                start=time.perf_counter()
                if segment<=2<<20:
                    for j in range(0,len(buf),segment):
                        out.update(call('GET','/file?id='+ident,span=f'bytes={j}-{j+segment-1}'))
                else:
                    c.request('GET','/file?id='+ident,headers={'Authorization':'Bearer '+key})
                    reader=c.getresponse();assert reader.status==200
                    while True:
                        chunk=reader.read(512*1024)
                        if not chunk:break
                        out.update(chunk)
                downs.append(len(buf)/1e6/(time.perf_counter()-start));assert out.hexdigest()==ident
                assert json.loads(call('GET','/verify?id='+ident))['verified']==ident
                del buf
            c.close()
            print(name,'TLS loopback 3 x 128MiB, MB/s, median upload %.2f download %.2f'%(statistics.median(ups),statistics.median(downs)), 'SHA256 PASS',flush=True)
        finally:
            child.terminate();child.wait()
measure(old,'v0.3');measure(new,'v0.4')
