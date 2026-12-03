package kr.co.rotex.ysync.batch;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 사용자(EM_CODE)별 락. 일배치와 실시간이 같은 사용자를 동시에 쓰지 않도록 한다.
 * 잠금 중이면 호출자는 건너뛰고 YS_PENDING에 넣는 식으로 처리한다.
 */
public final class KeyedLock {
    private final ConcurrentMap<String, Boolean> held = new ConcurrentHashMap<>();

    /** @return 잠금 획득 여부. 획득했다면 반드시 {@link #unlock}. */
    public boolean tryLock(String key) { return held.putIfAbsent(key, Boolean.TRUE) == null; }

    public void unlock(String key) { held.remove(key); }

    public int size() { return held.size(); }
}
