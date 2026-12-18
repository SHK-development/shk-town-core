package kr.shkworld.shktown.core.civil;

/**
 * 시스템 범죄(자판기 털기 등)를 새로 시작해도 되는지 묻는 곳 (CIVIL-REQ-029, POL-099 D-030). 경찰 기능이 구현하고 범죄 기능이 부른다.
 * 시작할 때 한 번만 묻는다. 시작한 뒤 인원이 줄어도 진행 중인 범죄에는 쓰지 않는다.
 */
public interface SystemCrimeGate {
    /** 경찰 기능이 꺼져 연결되지 않았을 때: 출근 경찰 0명과 같으므로 막는다. */
    SystemCrimeGate CLOSED = new SystemCrimeGate() {
        @Override
        public boolean canStart() {
            return false;
        }

        @Override
        public int required() {
            return 0;
        }
    };

    boolean canStart();

    /** 필요 인원 (안내 문구용). */
    int required();
}
