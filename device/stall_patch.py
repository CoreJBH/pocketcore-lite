import re,sys
J='app/src/main/java/com/corejbh/pocketcorelite/'
def ed(f,*prs):
    s=open(J+f).read()
    for a,b,least in prs:
        n=s.count(a); assert n>=least,(f,a,n); s=s.replace(a,b)
    open(J+f,'w').write(s)
s=open(J+'chain/ChainArchiver.kt').read()
raw=('MOST_RAW = 2_500_000_000L','MOST_RAW = 500_000_000L',1) if 'MOST_RAW' in s else ('mostRawBytes: Long = 4_000_000_000','mostRawBytes: Long = 500_000_000',1)
V=sys.argv[1]
if V=='upgrade':
    # Only smaller packs, so that the folder holds several before the app is replaced.
    ed('archive/CloudArchive.kt',('packBytes: Int = 64 shl 20','packBytes: Int = 8 shl 20',1)); sys.exit(0)
ed('chain/ChainArchiver.kt',raw,('pruneStepBytes: Long = 768L shl 20','pruneStepBytes: Long = 96L shl 20',1),('640L shl 20','80L shl 20',1))
ed('archive/CloudArchive.kt',('packBytes: Int = 64 shl 20','packBytes: Int = 8 shl 20',1))
s=open(J+'archive/CloudArchive.kt').read(); i=s.index('internal fun send('); j=s.index('store.upload(',i); k=s.index('\n',j)
s=s[:k]+'\n        Thread.sleep(8_000) // a slow connection\n        if (++tries % 3 == 0) throw PlaceException(PlaceProblem.OFFLINE, "trial: no answer")'+s[k:]
s+='\n\nprivate var tries = 0\n'
open(J+'archive/CloudArchive.kt','w').write(s); print(s[i:k+120])
