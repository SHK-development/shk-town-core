package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.common.TextWidth;
import kr.shkworld.shktown.core.workbench.CycleResult;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;
import java.util.stream.Collectors;

/** 한 회차의 성공·실패와 얻은 것·잃은 것을 적은 문구. */
public final class ResultText {
    /** 창 제목 한 줄에 들어가는 폭(픽셀). */
    private static final int TITLE_WIDTH = 158;

    private final Messages messages;

    public ResultText(Messages messages) {
        this.messages = messages;
    }

    /** 채팅과 조리대 위에 쓰는 문구. 실패했을 때 남은 재료까지 적는다. */
    public Component full(WorkbenchSession session, CycleResult result) {
        var action = session.action(messages);
        if (result.success()) {
            return messages.get("workbench.result.success", "action", action, "items", names(result.gained()));
        }
        if (result.lost().isEmpty()) {
            return messages.get("workbench.result.failure-kept", "action", action);
        }
        return result.kept().isEmpty() ? messages.get("workbench.result.failure", "action", action, "items", names(result.lost()))
                : messages.get("workbench.result.failure-part", "action", action, "items", names(result.lost()), "kept", names(result.kept()));
    }

    /** 창 제목에 쓰는 문구. 이름이 다 들어가지 않으면 개수만 적는다. */
    public Component title(WorkbenchSession session, CycleResult result) {
        var action = session.action(messages);
        if (!result.success() && result.lost().isEmpty()) {
            return messages.get("workbench.result.failure-kept", "action", action);
        }
        var items = result.success() ? result.gained() : result.lost();
        var named = messages.get(result.success() ? "workbench.result.success" : "workbench.result.failure",
                "action", action, "items", names(items));
        if (TextWidth.of(PlainTextComponentSerializer.plainText().serialize(named)) <= TITLE_WIDTH) {
            return named;
        }
        int count = items.values().stream().mapToInt(Integer::intValue).sum();
        return messages.get(result.success() ? "workbench.result.success-count" : "workbench.result.failure-count",
                "action", action, "count", count);
    }

    private String names(Map<String, Integer> items) {
        return items.entrySet().stream().map(e -> PlainTextComponentSerializer.plainText().serialize(messages.get(
                "workbench.result.item", "item", CustomItems.displayName(e.getKey()), "count", e.getValue())))
                .collect(Collectors.joining(", "));
    }
}
