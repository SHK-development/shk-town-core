package kr.shkworld.shktown.core.pawn;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;

/**
 * {@code /전당포} 명령줄 해석과 아이템 ID 규칙 (Bukkit에 의존하지 않는다).
 * 화면(Glyphwork)이 보내는 값은 믿지 않는다: 여기서는 형식만 보고, 소지·원금·교환 여부는 거래 때 다시 판정한다.
 */
public final class PawnCommandLine {
    private PawnCommandLine() {}

    public sealed interface Request {
        /** @param all true면 가진 만큼 모두 */
        record Sell(String item, boolean all) implements Request {}

        record Exchange(String bundleId) implements Request {}

        record Open(String item) implements Request {}

        /** 감정용 돋보기 묶음을 산다. */
        enum BuyMagnifier implements Request { INSTANCE }

        /** 감정 라이센스를 산다. */
        enum BuyLicense implements Request { INSTANCE }

        /** 형식이 맞지 않다. */
        enum Usage implements Request { INSTANCE }
    }

    public static final String SELL = "판매";
    public static final String EXCHANGE = "교환";
    public static final String OPEN = "개봉";
    public static final String BUY = "구매";
    public static final String MAGNIFIER = "돋보기";
    public static final String LICENSE = "라이센스";
    public static final String ALL = "전부";
    /** 현금다발 ID로 받는 최대 길이 (UUID는 36자). 터무니없이 긴 값은 형식 오류로 본다. */
    private static final int MAX_ID = 64;

    public static Request parse(String[] args) {
        if (args.length == 0) {
            return Request.Usage.INSTANCE;
        }
        return switch (args[0]) {
            case SELL -> args.length == 3 && (args[2].equals("1") || args[2].equals(ALL))
                    ? new Request.Sell(args[1], args[2].equals(ALL)) : Request.Usage.INSTANCE;
            case EXCHANGE -> args.length == 2 && !args[1].isBlank() && args[1].length() <= MAX_ID
                    ? new Request.Exchange(args[1]) : Request.Usage.INSTANCE;
            case OPEN -> args.length == 2 ? new Request.Open(args[1]) : Request.Usage.INSTANCE;
            case BUY -> args.length != 2 ? Request.Usage.INSTANCE : switch (args[1]) {
                case MAGNIFIER -> Request.BuyMagnifier.INSTANCE;
                case LICENSE -> Request.BuyLicense.INSTANCE;
                default -> Request.Usage.INSTANCE;
            };
            default -> Request.Usage.INSTANCE;
        };
    }

    /** {@code shktown:recycling_battery} → {@code recycling_battery} (UI 값은 네임스페이스를 뺀 이름을 쓴다). */
    public static String shortId(String id) {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(colon + 1);
    }

    /** 네임스페이스를 뺀 이름이나 전체 ID로 알려진 아이템 ID를 찾는다. */
    public static Optional<String> resolve(Collection<String> known, String input) {
        var wanted = input.toLowerCase(Locale.ROOT);
        for (var id : known) {
            if (id.equalsIgnoreCase(wanted) || shortId(id).equalsIgnoreCase(wanted)) {
                return Optional.of(id);
            }
        }
        return Optional.empty();
    }
}
