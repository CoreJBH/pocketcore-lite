"""Signs an APK with APK Signature Scheme v2, replacing any earlier signing block."""
import sys,struct,hashlib
from cryptography import x509
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import padding,rsa,ec
src,key,crt,dst=sys.argv[1:5]
b=open(src,'rb').read()
k=serialization.load_pem_private_key(open(key,'rb').read(),None); c=x509.load_pem_x509_certificate(open(crt,'rb').read())
e=b.rfind(b'PK\5\6'); assert e>=0 and e+22+struct.unpack_from('<H',b,e+20)[0]==len(b)
cdsize,cdoff=struct.unpack_from('<II',b,e+12); assert cdoff+cdsize==e
start=cdoff
if b[cdoff-16:cdoff]==b'APK Sig Block 42':
    n=struct.unpack_from('<Q',b,cdoff-24)[0]; start=cdoff-n-8; assert struct.unpack_from('<Q',b,start)[0]==n
body,cd=b[:start],b[cdoff:e]
eocd=bytearray(b[e:]); struct.pack_into('<I',eocd,16,start); eocd=bytes(eocd)
lp=lambda x:struct.pack('<I',len(x))+x
M=1<<20; d=[]
for s in(body,cd,eocd):
    for i in range(0,len(s),M):
        p=s[i:i+M]; d.append(hashlib.sha256(b'\xa5'+struct.pack('<I',len(p))+p).digest())
top=hashlib.sha256(b'\x5a'+struct.pack('<I',len(d))+b''.join(d)).digest()
alg=0x0103 if isinstance(k,rsa.RSAPrivateKey) else 0x0201
der=c.public_bytes(serialization.Encoding.DER)
signed=lp(lp(struct.pack('<I',alg)+lp(top)))+lp(lp(der))+lp(b'')
sig=k.sign(signed,padding.PKCS1v15(),hashes.SHA256()) if alg==0x0103 else k.sign(signed,ec.ECDSA(hashes.SHA256()))
pub=c.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)
assert pub==k.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)
signer=lp(signed)+lp(lp(struct.pack('<I',alg)+lp(sig)))+lp(pub)
v=lp(lp(signer))
pair=lambda i,x:struct.pack('<QI',len(x)+4,i)+x
pairs=pair(0x7109871a,v)
pad=-(len(pairs)+8+12+24)%4096; pairs+=pair(0x42726577,b'\0'*pad)
n=len(pairs)+24; block=struct.pack('<Q',n)+pairs+struct.pack('<Q',n)+b'APK Sig Block 42'
eo=bytearray(eocd); struct.pack_into('<I',eo,16,start+len(block))
open(dst,'wb').write(body+block+cd+bytes(eo))
print('sha1',c.fingerprint(hashes.SHA1()).hex(':').upper(),'bytes',len(body)+len(block)+len(cd)+len(eo))
