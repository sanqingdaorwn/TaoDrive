import subprocess as sp, ssl, http.client, pathlib, json, time, hashlib, os
from pathlib import Path
base=Path(__file__).resolve().parent
os.chdir(base/'build/isolated')
java=Path(os.environ.get('JAVA_HOME',r'C:\Temp\jmd-jdk17\jdk-17.0.20.1+1'))/'bin'
jar=base/'android/zxing.jar'
sp.run([java/'javac.exe','-cp',jar,'-d','.',base/'CheckQR.java'],check=True)
p=sp.Popen([str(Path('TaoDrive.exe').resolve()),'--local-test'])
try:
 time.sleep(.8)
 assert p.poll() is None
 qr=json.loads(sp.check_output([java/'java.exe','-cp','.;'+str(jar),'CheckQR']))
 assert qr['hosts'][0]=='127.0.0.1:24483'
 cert=Path('TaoVault/identity.pem').read_text().split('-----BEGIN EC')[0]
 tls=ssl.create_default_context(cadata=cert)
 tls.check_hostname=False
 c=http.client.HTTPSConnection('127.0.0.1',24483,context=tls,timeout=5)
 c.connect()
 assert hashlib.sha256(c.sock.getpeercert(True)).hexdigest()==qr['pin']
 key=qr['pair']
 def call(method,url,b=None,byte_range=None):
  h={'Authorization':'Bearer '+key}
  if byte_range:h['Range']=byte_range
  c.request(method,url,b,h)
  r=c.getresponse()
  assert r.status in (200,206),r.status
  return r.read()
 key=json.loads(call('POST','/pair',b''))['key']
 data=os.urandom(3000000)
 ident=hashlib.sha256(data).hexdigest()
 u='/upload?id='+ident+'&name=test.mp4&size='+str(len(data))
 call('PUT',u+'&offset=0',data[:2097152])
 assert json.loads(call('GET',u))['offset']==2097152
 assert json.loads(call('PUT',u+'&offset=2097152',data[2097152:]))['done']
 assert json.loads(call('GET','/verify?id='+ident))['verified']==ident
 assert call('GET','/file?id='+ident,None,'bytes=2000000-2200000')==data[2000000:2200001]
 assert call('GET','/file?id='+ident)==data
 assert any(x['ID']==ident for x in json.loads(call('GET','/list')))
 print('PASS ZXing QR -> pinned TLS -> pair -> resume -> verify -> seek -> download -> list')
finally:
 p.terminate()
 p.wait()
