package kr.shkworld.shktown.integration.placeholder;

final class BagState {
    private BagState() {}

    /**
     * 가방 상태 요약: 빈 칸 수(상위 32비트)와 전체 수량 합(하위). 물건을 넣고 빼면 바뀌므로 "가방 공간" 표지가
     * 2초 캐시에 묶이지 않는다 (공동 검수 상점 상태 갱신). 같은 수만큼 바꿔 넣는 경우는 놓칠 수 있고, 실제 거래는 다시 검증한다.
     */
    static long of(org.bukkit.inventory.ItemStack[] contents) {
        long empty = 0;
        long amount = 0;
        for (var stack : contents) {
            if (stack == null || stack.getType().isAir()) {
                empty++;
            } else {
                amount += stack.getAmount();
            }
        }
        return (empty << 32) | (amount & 0xffffffffL);
    }
}
