package go;

import android.content.Context;
import androidx.activity.h;
import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.logging.Logger;

/* loaded from: classes.dex */
public class Seq {
    static final RefTracker tracker;
    private static Logger log = Logger.getLogger("GoSeq");
    private static final int NULL_REFNUM = 41;
    public static final Ref nullRef = new Ref(NULL_REFNUM, null);
    private static final GoRefQueue goRefQueue = new GoRefQueue();

    public interface GoObject {
        int incRefnum();
    }

    public static class GoRef extends PhantomReference<GoObject> {
        final int refnum;

        public GoRef(int i6, GoObject goObject, GoRefQueue goRefQueue) {
            super(goObject, goRefQueue);
            if (i6 > 0) {
                throw new RuntimeException(h.r("GoRef instantiated with a Java refnum ", i6));
            }
            this.refnum = i6;
        }
    }

    public static class GoRefQueue extends ReferenceQueue<GoObject> {
        private final Collection<GoRef> refs = Collections.synchronizedCollection(new HashSet());

        public GoRefQueue() {
            Thread thread = new Thread(new Runnable() { // from class: go.Seq.GoRefQueue.1
                @Override // java.lang.Runnable
                public void run() {
                    while (true) {
                        try {
                            GoRef goRef = (GoRef) GoRefQueue.this.remove();
                            GoRefQueue.this.refs.remove(goRef);
                            Seq.destroyRef(goRef.refnum);
                            goRef.clear();
                        } catch (InterruptedException unused) {
                        }
                    }
                }
            });
            thread.setDaemon(true);
            thread.setName("GoRefQueue Finalizer Thread");
            thread.start();
        }

        public void track(int i6, GoObject goObject) {
            this.refs.add(new GoRef(i6, goObject, this));
        }
    }

    public interface Proxy extends GoObject {
    }

    public static final class Ref {
        public final Object obj;
        private int refcnt;
        public final int refnum;

        public Ref(int i6, Object obj) {
            if (i6 < 0) {
                throw new RuntimeException(h.r("Ref instantiated with a Go refnum ", i6));
            }
            this.refnum = i6;
            this.refcnt = 0;
            this.obj = obj;
        }

        public static /* synthetic */ int access$110(Ref ref) {
            int i6 = ref.refcnt;
            ref.refcnt = i6 - 1;
            return i6;
        }

        public void inc() {
            int i6 = this.refcnt;
            if (i6 != Integer.MAX_VALUE) {
                this.refcnt = i6 + 1;
                return;
            }
            throw new RuntimeException("refnum " + this.refnum + " overflow");
        }
    }

    public static final class RefMap {
        private int next = 0;
        private int live = 0;
        private int[] keys = new int[16];
        private Ref[] objs = new Ref[16];

        private void grow() {
            Ref[] refArr;
            int roundPow2 = roundPow2(this.live) * 2;
            int[] iArr = this.keys;
            if (roundPow2 > iArr.length) {
                iArr = new int[iArr.length * 2];
                refArr = new Ref[this.objs.length * 2];
            } else {
                refArr = this.objs;
            }
            int i6 = 0;
            int i7 = 0;
            while (true) {
                int[] iArr2 = this.keys;
                if (i6 >= iArr2.length) {
                    break;
                }
                Ref ref = this.objs[i6];
                if (ref != null) {
                    iArr[i7] = iArr2[i6];
                    refArr[i7] = ref;
                    i7++;
                }
                i6++;
            }
            for (int i8 = i7; i8 < iArr.length; i8++) {
                iArr[i8] = 0;
                refArr[i8] = null;
            }
            this.keys = iArr;
            this.objs = refArr;
            this.next = i7;
            if (this.live == i7) {
                return;
            }
            throw new RuntimeException("bad state: live=" + this.live + ", next=" + this.next);
        }

        private static int roundPow2(int i6) {
            int i7 = 1;
            while (i7 < i6) {
                i7 *= 2;
            }
            return i7;
        }

        public Ref get(int i6) {
            int binarySearch = Arrays.binarySearch(this.keys, 0, this.next, i6);
            if (binarySearch >= 0) {
                return this.objs[binarySearch];
            }
            return null;
        }

        public void put(int i6, Ref ref) {
            if (ref == null) {
                throw new RuntimeException("put a null ref (with key " + i6 + ")");
            }
            int binarySearch = Arrays.binarySearch(this.keys, 0, this.next, i6);
            if (binarySearch >= 0) {
                Ref[] refArr = this.objs;
                if (refArr[binarySearch] == null) {
                    refArr[binarySearch] = ref;
                    this.live++;
                }
                if (refArr[binarySearch] == ref) {
                    return;
                }
                throw new RuntimeException("replacing an existing ref (with key " + i6 + ")");
            }
            if (this.next >= this.keys.length) {
                grow();
                binarySearch = Arrays.binarySearch(this.keys, 0, this.next, i6);
            }
            int i7 = ~binarySearch;
            int i8 = this.next;
            if (i7 < i8) {
                int[] iArr = this.keys;
                int i9 = i7 + 1;
                System.arraycopy(iArr, i7, iArr, i9, i8 - i7);
                Ref[] refArr2 = this.objs;
                System.arraycopy(refArr2, i7, refArr2, i9, this.next - i7);
            }
            this.keys[i7] = i6;
            this.objs[i7] = ref;
            this.live++;
            this.next++;
        }

        public void remove(int i6) {
            int binarySearch = Arrays.binarySearch(this.keys, 0, this.next, i6);
            if (binarySearch >= 0) {
                Ref[] refArr = this.objs;
                if (refArr[binarySearch] != null) {
                    refArr[binarySearch] = null;
                    this.live--;
                }
            }
        }
    }

    public static final class RefTracker {
        private static final int REF_OFFSET = 42;
        private int next = REF_OFFSET;
        private final RefMap javaObjs = new RefMap();
        private final IdentityHashMap<Object, Integer> javaRefs = new IdentityHashMap<>();

        public synchronized void dec(int i6) {
            if (i6 <= 0) {
                Seq.log.severe("dec request for Go object " + i6);
                return;
            }
            if (i6 == Seq.nullRef.refnum) {
                return;
            }
            Ref ref = this.javaObjs.get(i6);
            if (ref == null) {
                throw new RuntimeException("referenced Java object is not found: refnum=" + i6);
            }
            Ref.access$110(ref);
            if (ref.refcnt <= 0) {
                this.javaObjs.remove(i6);
                this.javaRefs.remove(ref.obj);
            }
        }

        public synchronized Ref get(int i6) {
            if (i6 < 0) {
                throw new RuntimeException("ref called with Go refnum " + i6);
            }
            if (i6 == Seq.NULL_REFNUM) {
                return Seq.nullRef;
            }
            Ref ref = this.javaObjs.get(i6);
            if (ref != null) {
                return ref;
            }
            throw new RuntimeException("unknown java Ref: " + i6);
        }

        public synchronized int inc(Object obj) {
            if (obj == null) {
                return Seq.NULL_REFNUM;
            }
            if (obj instanceof Proxy) {
                return ((Proxy) obj).incRefnum();
            }
            Integer num = this.javaRefs.get(obj);
            if (num == null) {
                int i6 = this.next;
                if (i6 == Integer.MAX_VALUE) {
                    throw new RuntimeException("createRef overflow for " + obj);
                }
                this.next = i6 + 1;
                num = Integer.valueOf(i6);
                this.javaRefs.put(obj, num);
            }
            int intValue = num.intValue();
            Ref ref = this.javaObjs.get(intValue);
            if (ref == null) {
                ref = new Ref(intValue, obj);
                this.javaObjs.put(intValue, ref);
            }
            ref.inc();
            return intValue;
        }

        public synchronized void incRefnum(int i6) {
            Ref ref = this.javaObjs.get(i6);
            if (ref == null) {
                throw new RuntimeException("referenced Java object is not found: refnum=" + i6);
            }
            ref.inc();
        }
    }

    static {
        System.loadLibrary("v2ray");
        init();
        Universe.touch();
        tracker = new RefTracker();
    }

    private Seq() {
    }

    public static void decRef(int i6) {
        tracker.dec(i6);
    }

    public static native void destroyRef(int i6);

    public static Ref getRef(int i6) {
        return tracker.get(i6);
    }

    public static int incGoObjectRef(GoObject goObject) {
        return goObject.incRefnum();
    }

    public static native void incGoRef(int i6, GoObject goObject);

    public static int incRef(Object obj) {
        return tracker.inc(obj);
    }

    public static void incRefnum(int i6) {
        tracker.incRefnum(i6);
    }

    private static native void init();

    public static void setContext(Context context) {
        setContext((Object) context);
    }

    public static native void setContext(Object obj);

    public static void touch() {
    }

    public static void trackGoRef(int i6, GoObject goObject) {
        if (i6 > 0) {
            throw new RuntimeException(h.r("trackGoRef called with Java refnum ", i6));
        }
        goRefQueue.track(i6, goObject);
    }
}
