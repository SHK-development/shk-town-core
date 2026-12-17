package kr.shkworld.shktown.core.transit;

/** 안전한 도착 자리를 찾기 위해 월드를 읽는 최소 창구 (Bukkit과 분리). 청크가 이미 로드돼 있어야 한다. */
public interface Terrain {
    enum Cell {
        /** 몸이 들어가도 안전한 빈 칸 (공기·풀·눈 조각 등). */
        PASSABLE,
        /** 딛고 설 수 있는 단단한 칸. */
        SOLID,
        /** 서거나 들어가면 안 되는 칸: 용암·불·선인장·액체·월드 밖 등. */
        HAZARD
    }

    Cell cell(int x, int y, int z);
}
