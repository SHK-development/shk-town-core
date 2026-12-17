package kr.shkworld.shktown.integration.meoweco;

import kr.shkworld.shktown.core.economy.ReceiptPayments;

import com.xiaoyiluck.meoweco.api.MeowEcoAPI;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * MeowEco 26.11.0 영수증 API 어댑터. 동작 근거는 economy.md 4.2.1, 8.1, 8.3의 런타임 확인 결과다.
 * MeowEco 버전을 바꾸면 샌드박스에서 같은 동작을 다시 확인해야 한다.
 *
 * <p>이 클래스는 MeowEco 타입을 참조하므로 MeowEco 플러그인이 활성화된 경우에만 생성해야 한다.
 */
public final class MeowEcoReceiptPayments implements ReceiptPayments {
    /** 영수증 동작(판정표, 영수증 상태 문자열)을 런타임으로 확인한 버전. 다른 버전이면 제한 모드 (S9 M3·D2). */
    public static final String SUPPORTED_VERSION = "26.11.0";

    /** 플러그인 버전이 검증한 버전과 정확히 같은가. */
    public static boolean supports(String version) {
        return SUPPORTED_VERSION.equals(version);
    }

    /**
     * MeowEco의 playerTrade 표시: 승급 결제 등 Core 결제는 플레이어 간 거래가 아니고(false), 송금만 플레이어 간
     * 거래다(true, 송금할 수 없는 자금을 뺀다). MeowEco 고유 개념이라 인터페이스에는 메서드 이름으로만 드러낸다.
     */
    private static final boolean CORE_PAYMENT = false;
    private static final boolean PLAYER_TRADE = true;

    private final Supplier<MeowEcoAPI> api;

    public MeowEcoReceiptPayments(Supplier<MeowEcoAPI> api) {
        this.api = api;
    }

    /** 운영용: 호출 시점마다 MeowEco의 현재 API 인스턴스를 얻는다. */
    public static MeowEcoReceiptPayments fromServer() {
        return new MeowEcoReceiptPayments(() -> MeowEcoAPI.get());
    }

    @Override
    public boolean available() {
        return api().isPresent();
    }

    /**
     * 시작 시 설정 검사용: MeowEco에 이 통화 ID가 등록되어 있는지 본다. 없는 통화로 출금하면 영수증 조회가
     * UNAVAILABLE이 되어 모든 요청이 보류로 쌓인다 (economy.md 8.6). MeowEco는 ID를 소문자로 찾으므로
     * 대소문자까지 등록된 ID와 정확히 같아야 통과한다.
     */
    public boolean hasCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            return false;
        }
        var provider = api();
        if (provider.isEmpty()) {
            return false;
        }
        try {
            var registered = provider.get().getCurrency(currency);
            return registered != null && currency.equals(registered.getId());
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    @Override
    public java.util.Optional<BigDecimal> balance(UUID player, String currency) {
        var provider = api();
        if (provider.isEmpty() || player == null || currency == null) {
            return java.util.Optional.empty();
        }
        try {
            double available = provider.get().getAvailableBalance(player, currency);
            return Double.isFinite(available) ? java.util.Optional.of(BigDecimal.valueOf(available)) : java.util.Optional.empty();
        } catch (RuntimeException | LinkageError e) {
            return java.util.Optional.empty();
        }
    }

    @Override
    public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
        return debit(player, currency, amount, reference, CORE_PAYMENT);
    }

    @Override
    public DebitResult debitTransfer(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
        return debit(player, currency, amount, reference, PLAYER_TRADE);
    }

    /** MeowEco {@code refundReceipt}: 영수증이 DEBITED일 때 한 번만 환불한다 (economy.md 2장, ECONOMY-AC-003). */
    @Override
    public boolean refund(UUID player, String currency, ReceiptReference reference) {
        requireInput(player, currency, reference);
        var provider = api();
        if (provider.isEmpty()) {
            return false;
        }
        try {
            return provider.get().refundReceipt(player, currency, reference.value());
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference,
                              boolean playerTrade) {
        requireInput(player, currency, reference);
        double value = exactDouble(amount);
        // 출금과 직후 조회는 반드시 같은 인스턴스로 한다 (중간에 Provider가 재로드되어 다른 대상을 보지 않도록).
        var provider = api();
        if (provider.isEmpty()) {
            return new DebitResult(DebitOutcome.NOT_ATTEMPTED, null, "MeowEco API를 얻지 못함");
        }
        var meowEco = provider.get();
        boolean debited;
        try {
            debited = meowEco.debitWithReceipt(player, currency, value, reference.value(), playerTrade);
        } catch (RuntimeException | LinkageError e) {
            // 실행 여부 불명. 이후 조회가 MISSING이어도 낙관하지 않으므로 조회하지 않는다.
            return new DebitResult(DebitOutcome.UNKNOWN, null, "출금 중 예외: " + summary(e));
        }
        var lookup = lookup(meowEco, player, currency, reference);
        var outcome = judge(debited, lookup.state());
        return new DebitResult(outcome, lookup.state(), "debit=" + debited + ", receipt=" + lookup.raw());
    }

    @Override
    public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
        requireInput(player, currency, reference);
        return api().map(meowEco -> lookup(meowEco, player, currency, reference))
                .orElseGet(() -> new ReceiptLookup(ReceiptState.UNAVAILABLE, null));
    }

    /**
     * 판정표 (economy.md 4.4, ECONOMY-RISK-013). 출금이 false여도 실제로 실행되었을 수 있으므로 MISSING만 "안 됨"의
     * 관측으로 인정하고, 출금이 true여도 DEBITED가 확인되어야 확정으로 본다. 나머지는 모두 UNKNOWN.
     */
    static DebitOutcome judge(boolean debited, ReceiptState observed) {
        if (debited) {
            return observed == ReceiptState.DEBITED ? DebitOutcome.DEBITED : DebitOutcome.UNKNOWN;
        }
        return observed == ReceiptState.MISSING ? DebitOutcome.NOT_DEBITED : DebitOutcome.UNKNOWN;
    }

    private static ReceiptLookup lookup(MeowEcoAPI meowEco, UUID player, String currency, ReceiptReference reference) {
        String raw;
        try {
            raw = meowEco.getReceiptState(player, currency, reference.value());
        } catch (RuntimeException | LinkageError e) {
            return new ReceiptLookup(ReceiptState.UNAVAILABLE, "예외: " + summary(e));
        }
        return new ReceiptLookup(parse(raw), raw);
    }

    /** 확인된 4개 값만 인정한다. RESERVED 등 그 밖의 값과 null은 조회 불가로 다룬다. 대소문자는 정규화하지 않는다. */
    static ReceiptState parse(String raw) {
        if (raw == null) {
            return ReceiptState.UNAVAILABLE;
        }
        for (var state : ReceiptState.values()) {
            if (state.name().equals(raw)) {
                return state;
            }
        }
        return ReceiptState.UNAVAILABLE;
    }

    private Optional<MeowEcoAPI> api() {
        try {
            return Optional.ofNullable(api.get());
        } catch (RuntimeException | LinkageError e) {
            return Optional.empty();
        }
    }

    private static void requireInput(UUID player, String currency, ReceiptReference reference) {
        if (player == null || reference == null) {
            throw new IllegalArgumentException("플레이어와 영수증 reference가 필요합니다.");
        }
        if (currency == null || currency.isBlank()) {
            throw new IllegalArgumentException("통화가 비어 있습니다.");
        }
    }

    /** MeowEco API는 double을 받는다. 양수이고 double로 정확히 표현되는 금액만 보낸다 (조용한 반올림 방지). */
    static double exactDouble(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("출금 금액은 0보다 커야 합니다: " + amount);
        }
        double value = amount.doubleValue();
        if (!Double.isFinite(value) || BigDecimal.valueOf(value).compareTo(amount) != 0) {
            throw new IllegalArgumentException("금액을 double로 정확히 표현할 수 없습니다: " + amount);
        }
        return value;
    }

    private static String summary(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
