package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.admin.TransactionCommands;
import kr.shkworld.shktown.config.VerifiedVersions;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.integration.meoweco.MeowEcoReceiptPayments;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.ShutdownLedger;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.service.economy.ShutdownRecords;
import kr.shkworld.shktown.service.economy.TransactionRecoveryService;
import kr.shkworld.shktown.service.license.PromotionRecovery;
import kr.shkworld.shktown.service.license.PromotionService;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/** 경제 거래: 영수증 결제(MeowEco), 진행 중 거래 목록, 점검·복구, 종료 기록 (S9 H1·D1·D2). */
public final class EconomyBootstrap {
    private static final int SWEEP_PERIOD_MINUTES = 10;
    private final JavaPlugin plugin;
    private final ShutdownLedger ledger;
    /** 승급과 점검이 공유하는 진행 중 거래 목록. DB·MeowEco 준비 전이면 null. */
    private InFlightTransactions inFlight;
    private EconomyTransactionRepository journal;
    private MeowEcoReceiptPayments payments;
    private boolean verified;
    /** 영수증 결제를 쓸 수 없는 이유 (아이템 구매가 막힘, POL-087). 쓸 수 있으면 null. */
    private String purchaseBlock;
    /** 거래 확정 시 국고 귀속 훅 (S14). {@link #promotions}·{@link #itemPurchases}를 부르기 전에 정한다. */
    private kr.shkworld.shktown.service.treasury.RevenueSink revenue = kr.shkworld.shktown.service.treasury.RevenueSink.NONE;

    public void useRevenue(kr.shkworld.shktown.service.treasury.RevenueSink revenue) {
        this.revenue = revenue;
    }

    /** 돈 이동 장부 (bank.md 3장). {@link #connect} 뒤, 서비스를 만들기 전에 부른다. */
    private kr.shkworld.shktown.service.bank.LedgerHook moneyLedger = kr.shkworld.shktown.service.bank.LedgerHook.NONE;

    public void useLedger(kr.shkworld.shktown.service.bank.LedgerHook ledger) {
        this.moneyLedger = ledger;
        if (journal != null) {
            this.revenue = new kr.shkworld.shktown.service.bank.LedgerRevenueSink(revenue, ledger, journal);
        }
    }

    public EconomyBootstrap(JavaPlugin plugin) {
        this.plugin = plugin;
        this.ledger = new ShutdownLedger(plugin.getDataFolder().toPath().resolve("shutdown-records"));
    }

    /** DB 준비 뒤: 결제 어댑터 확인, 점검·복구 명령 연결, 시작 점검 예약. */
    public void connect(DataSource database, LifeLicenseRepository licenses, String currency, kr.shkworld.shktown.service.audit.AdminAudit audit) {
        payments = receiptPayments(currency);
        verified = payments != null && receiptsVerified();
        // 승급(진행 중 등록)과 점검·관리자 해소(진행 중 확인)는 반드시 같은 목록을 공유한다.
        journal = new EconomyTransactionRepository();
        inFlight = new InFlightTransactions();
        var records = new ShutdownRecords(database, journal, ledger, Clock.systemUTC());
        TransactionRecoveryService recovery = null;
        if (payments != null) {
            recovery = new TransactionRecoveryService(database, journal, payments, inFlight, Clock.systemUTC(),
                    verified);
            new TransactionCommands(plugin, recovery, new PromotionRecovery(database, recovery, licenses), audit)
                    .enable();
        }
        // S9 D2: 미검증 버전이면 자동 점검을 등록하지 않는다 (종료 기록 반영은 MeowEco를 부르지 않으므로 그대로).
        scheduleStartupChecks(records, verified ? recovery : null);
        if (purchaseBlock != null) {
            alertPurchaseBlock();
        }
    }

    /**
     * POL-087 (D-021 A): 구매가 막힌 상태를 플레이어가 겪기 전에 운영진이 알게 한다. 콘솔 SEVERE 한 번, 그리고 경제 점검 권한이
     * 있는 운영진에게 지금 접속해 있으면 바로, 이후에는 접속할 때마다 알린다.
     */
    private void alertPurchaseBlock() {
        var text = "[SHK] 아이템 구매 차단 중: " + purchaseBlock
                + ". 도구·농지 서류·도축 입장권·창고 확장 구매를 막고 있습니다(돈은 빠지지 않음). MeowEco 버전과 economy.currency를 확인하세요.";
        plugin.getLogger().severe(text);
        var staff = TransactionCommands.INSPECT;
        plugin.getServer().getOnlinePlayers().stream().filter(player -> player.hasPermission(staff))
                .forEach(player -> player.sendMessage(text));
        plugin.getServer().getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
                if (event.getPlayer().hasPermission(staff)) {
                    event.getPlayer().sendMessage(text);
                }
            }
        }, plugin);
    }

    /** 아이템 구매가 막힌 이유, 쓸 수 있으면 null (상태 점검·테스트용). */
    public String purchaseBlock() {
        return purchaseBlock;
    }

    /** 영수증 결제를 검증된 버전으로 쓸 수 있으면 승급 서비스, 아니면 null (승급만 비활성). {@link #connect} 뒤에 부른다. */
    public PromotionService promotions(LifeLicenseRepository licenses) {
        return !verified ? null : new PromotionService(journal, payments, licenses, inFlight,
                Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 아이템 구매용 영수증 결제 서비스. 검증된 MeowEco가 없으면 null (구매를 거절한다, POL-087). */
    /** 사망 페널티 (영수증 검증된 MeowEco가 있을 때만, 아니면 null = 페널티 없음). */
    public kr.shkworld.shktown.service.economy.DeathPenaltyService deathPenalties(DataSource database, String currency,
            java.util.function.Supplier<java.math.BigDecimal> percent, kr.shkworld.shktown.message.Messages messages,
            kr.shkworld.shktown.service.health.DeathInsurance insurance) {
        return !verified ? null : new kr.shkworld.shktown.service.economy.DeathPenaltyService(plugin,
                journal, payments, inFlight, new kr.shkworld.shktown.task.PlayerTasks(plugin, database), messages, currency,
                percent, insurance, moneyLedger, Clock.systemUTC());
    }

    public kr.shkworld.shktown.service.economy.ItemPurchaseService itemPurchases() {
        return !verified ? null : new kr.shkworld.shktown.service.economy.ItemPurchaseService(journal, payments,
                inFlight, Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 기차표 구매 (transit.md 10장). 다른 아이템 구매와 절차가 같고 거래 유형만 다르다. */
    public kr.shkworld.shktown.service.economy.ItemPurchaseService ticketPurchases() {
        return !verified ? null : new kr.shkworld.shktown.service.economy.ItemPurchaseService(
                kr.shkworld.shktown.service.transit.TrainTickets.TX_TYPE, journal, payments, inFlight, Clock.systemUTC(),
                UUID::randomUUID, revenue);
    }

    /** 교통 요금 서비스 (transit.md). 검증된 MeowEco가 없으면 null (요금을 기록 없이 받지 않는다). */
    public kr.shkworld.shktown.service.transit.TripFareService transitFares() {
        return !verified ? null : new kr.shkworld.shktown.service.transit.TripFareService(journal, payments, inFlight,
                Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 버스·택시 요금의 확보·정산·환불 (transit.md 10장). 검증된 MeowEco가 없으면 null (이용을 막는다). */
    public kr.shkworld.shktown.service.transit.TripEscrowService transitEscrow(
            kr.shkworld.shktown.persistence.transit.TripRecords trips,
            kr.shkworld.shktown.service.bank.LedgerHook ledger, String currency) {
        return !verified ? null : new kr.shkworld.shktown.service.transit.TripEscrowService(journal, trips, payments, inFlight,
                revenue, ledger, Clock.systemUTC(), currency);
    }

    /**
     * 경찰 이동 이용료 (civil-service.md CIVIL-REQ-026). 교통 요금과 같은 영수증 절차를 거래 유형 POLICE_TELEPORT_FEE로 쓴다.
     * 검증된 MeowEco가 없으면 null (이동을 막는다).
     */
    public kr.shkworld.shktown.service.transit.TripFareService policeTeleportFees() {
        return !verified ? null : new kr.shkworld.shktown.service.transit.TripFareService(
                kr.shkworld.shktown.service.civil.PoliceTeleportService.TX_TYPE, journal, payments, inFlight,
                Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 전당포 대리 감정료 (pawnshop.md, 거래 유형 PAWN_APPRAISAL). 검증된 MeowEco가 없으면 null (대리 감정을 막는다). */
    public kr.shkworld.shktown.service.transit.TripFareService pawnAppraisalFees() {
        return !verified ? null : new kr.shkworld.shktown.service.transit.TripFareService(
                kr.shkworld.shktown.listener.pawn.AppraisalSessions.TX_TYPE, journal, payments, inFlight,
                Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 전당포 돋보기 판매 (pawnshop.md, 거래 유형 PAWN_MAGNIFIER). 검증된 MeowEco가 없으면 null (판매를 막는다). */
    public kr.shkworld.shktown.service.economy.ItemPurchaseService pawnPurchases() {
        return !verified ? null : new kr.shkworld.shktown.service.economy.ItemPurchaseService(
                kr.shkworld.shktown.listener.pawn.Pawnshop.MAGNIFIER_TX_TYPE, journal, payments, inFlight,
                Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 수리비 결제 (repair.md). 검증된 MeowEco가 없으면 null (수리를 막는다). */
    public kr.shkworld.shktown.service.repair.RepairPaymentService repairPayments() {
        return !verified ? null : new kr.shkworld.shktown.service.repair.RepairPaymentService(journal, payments,
                inFlight, Clock.systemUTC(), UUID::randomUUID, revenue);
    }

    /** 송금 서비스 (bank.md). 검증된 MeowEco가 없으면 null (송금을 막는다, 기록 없는 이동을 만들지 않음). */
    public kr.shkworld.shktown.service.bank.BankTransferService bankTransfers(
            kr.shkworld.shktown.persistence.bank.BankStorage storage, kr.shkworld.shktown.service.bank.MoneyLedger ledger,
            kr.shkworld.shktown.core.bank.TransferRules rules, java.time.ZoneId zone) {
        return !verified ? null : new kr.shkworld.shktown.service.bank.BankTransferService(journal, payments, inFlight,
                storage, ledger, revenue, rules, zone, Clock.systemUTC(), UUID::randomUUID);
    }

    /**
     * 119 응급구조 선결제·일반 치료비 보관 (medical.md, 개발자 결정 2026-12-17 A안). 영수증 환불을 쓰므로 검증된 MeowEco가 아니면 null
     * (신고를 받지 않는다). 중앙 국고 몫은 거래 ID를 참조 키로 한 번만 입금한다.
     */
    public kr.shkworld.shktown.service.medical.RescuePaymentService rescuePayments(
            kr.shkworld.shktown.service.medical.RescuePaymentService.Service service,
            kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury,
            kr.shkworld.shktown.service.bank.LedgerHook ledger) {
        if (!verified) {
            return null;
        }
        var source = service.txType(); // 중앙 국고 입금 출처 = 거래 유형 (MEDICAL_RESCUE·MEDICAL_TREATMENT)
        return new kr.shkworld.shktown.service.medical.RescuePaymentService(service, journal, payments, inFlight,
                (c, tx, amount, now) -> {
                    var result = treasury.deposit(c, kr.shkworld.shktown.core.treasury.TreasuryTypes.STATE, amount,
                            kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind.DEPOSIT, "tx:" + tx, "system:" + source,
                            source, now.toEpochMilli());
                    if (result.outcome() == kr.shkworld.shktown.core.treasury.TreasuryTypes.Outcome.NO_ACCOUNT) {
                        throw new IllegalStateException("국고 계정이 없습니다"); // 확정을 막아 조용히 새지 않게 한다
                    }
                },
                (c, player, kind, amount, counterpart, ref) -> ledger.append(c, player, kind, amount, counterpart, ref, null),
                Clock.systemUTC(), UUID::randomUUID);
    }

    /**
     * 정착 지원금 (POL-090 OPEN-005). 입금(Vault)만 쓰므로 영수증 검증 여부와 관계없이 연다. 금액이 0이면 지급하지 않는다.
     * {@link #connect} 뒤에 부른다.
     */
    public kr.shkworld.shktown.service.economy.SettlementGrants settlementGrants(DataSource database, String currency,
                                                                               java.math.BigDecimal amount)
            throws IOException, SQLException {
        kr.shkworld.shktown.service.economy.SettlementGrants.initialize(database);
        var grants = new kr.shkworld.shktown.service.economy.SettlementGrants(database, journal, Clock.systemUTC(),
                UUID::randomUUID, currency, amount);
        grants.useLedger(moneyLedger);
        return grants;
    }

    /** 안전 종료 대기 조건: 끝나지 않은 거래 목록. */
    public List<String> unfinished() {
        return inFlight == null ? List.of()
                : inFlight.snapshot().entrySet().stream()
                        .map(e -> e.getKey() + " " + e.getValue().stage() + "/" + e.getValue().materials())
                        .sorted().toList();
    }

    /**
     * S9 M3·D2: MeowEco가 영수증 동작을 검증한 버전인가. 아니면 제한 모드: 신규 승급·자동 점검·거래 상태 변경(취소·승급
     * 확정)을 막고 조회(pending·inspect)만 허용한다. 판정표가 버전에 따라 달라지면 실제 출금된 거래를 취소할 수 있기 때문이다.
     */
    private boolean receiptsVerified() {
        var meowEco = plugin.getServer().getPluginManager().getPlugin("MeowEco");
        var version = meowEco == null ? null : meowEco.getPluginMeta().getVersion();
        var verified = VerifiedVersions.MEOWECO;
        if (verified.includes(plugin.getConfig(), version)) {
            return true;
        }
        purchaseBlock = "MeowEco 버전 " + version + "이(가) config.yml " + verified.key() + "에 없음";
        plugin.getLogger().severe("MeowEco 버전 " + version + "은(는) 영수증 동작을 검증한 버전("
                + String.join(", ", verified.list(plugin.getConfig())) + ")이 아닙니다. 확인한 버전이면 config.yml의 "
                + verified.key() + "에 넣고 재시작하세요. 제한 모드: 물건 구매·송금· 라이선스 승급·자동 점검·거래 취소·승급 확정을 막고 /shktx pending·inspect만 허용합니다.");
        return false;
    }

    /**
     * 영수증 결제를 쓸 수 있으면 어댑터, 아니면 null (승급·경제 관리 명령만 비활성, 다른 기능은 유지).
     * 없는 통화로 출금하면 모든 승급이 보류로 쌓이므로 등록 통화 ID와 정확히 같아야 한다.
     */
    private MeowEcoReceiptPayments receiptPayments(String currency) {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("MeowEco")) {
            purchaseBlock = "MeowEco가 활성화되어 있지 않음";
            plugin.getLogger().warning("MeowEco가 활성화되어 있지 않아 라이선스 승급과 경제 거래 관리 명령을 막습니다.");
            return null;
        }
        var payments = MeowEcoReceiptPayments.fromServer();
        if (currency.isEmpty() || !payments.hasCurrency(currency)) {
            purchaseBlock = "economy.currency '" + currency + "'가 MeowEco 통화 ID와 다름";
            plugin.getLogger().severe("economy.currency '" + currency
                    + "'가 MeowEco에 등록된 통화 ID와 정확히 일치하지 않습니다. 라이선스 승급과 경제 거래 관리 명령을 막습니다.");
            return null;
        }
        return payments;
    }

    /**
     * 시작 직후 종료 기록 반영(S9 H1)을 먼저 하고, 이어서 일관성 점검(보고만)과 자동 점검(T5), 이후 10분마다 자동 점검.
     * 마지막 갱신 후 10분이 지나야 대상이 되고 점검 주기도 10분이므로, 자동 처리까지는 보통 10~20분 걸린다. 진행 중
     * 거래는 건드리지 않는다. 영수증 결제를 쓸 수 없으면(recovery null) 종료 기록 반영만 한다.
     */
    private void scheduleStartupChecks(ShutdownRecords records, TransactionRecoveryService recovery) {
        var logger = plugin.getLogger();
        var scheduler = plugin.getServer().getScheduler();
        if (recovery == null) {
            scheduler.runTaskLaterAsynchronously(plugin, () -> importShutdownRecords(records), 100L);
            return;
        }
        scheduleSweeps(records, recovery, logger);
    }

    private void importShutdownRecords(ShutdownRecords records) {
        try {
            var report = records.importAll();
            if (!report.failures().isEmpty()) {
                plugin.getLogger().severe("종료 기록 반영 실패 (파일은 남겨 두고 다음 시작 때 다시 시도, 그 사이 해당 거래는 기존 점검·수동 복구 대상): "
                        + report);
            } else if (!report.empty()) {
                plugin.getLogger().warning("종료 기록 반영: " + report + " (보류 건은 /shktx pending)");
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "종료 기록을 읽지 못했습니다 (파일은 남김): " + ledger.directory(), e);
        }
    }

    private void scheduleSweeps(ShutdownRecords records, TransactionRecoveryService recovery, Logger logger) {
        var running = new AtomicBoolean();
        Runnable sweep = () -> {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            try {
                var report = recovery.sweep();
                if (report.skipped()) {
                    logger.warning("경제 거래 자동 점검 건너뜀: MeowEco를 쓸 수 없음");
                } else if (report.held() > 0) {
                    logger.warning("경제 거래 자동 점검: " + report + " (보류 건은 /shktx pending)");
                } else if (report.examined() > 0) {
                    logger.info("경제 거래 자동 점검: " + report);
                }
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "경제 거래 자동 점검 실패", e);
            } finally {
                running.set(false);
            }
        };
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskLaterAsynchronously(plugin, () -> {
            importShutdownRecords(records);
            try {
                for (var issue : recovery.consistency()) {
                    logger.warning("경제 거래 일관성 점검: " + issue);
                }
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "경제 거래 일관성 점검 실패", e);
            }
            sweep.run();
        }, 100L);
        // 미완료 거래 복구 스윕 주기 (config.yml economy.sweep-period-minutes, 기본 10분)
        long period = 20L * 60 * kr.shkworld.shktown.config.ConfigInts.within(plugin.getConfig().getConfigurationSection("economy"),
                "sweep-period-minutes", SWEEP_PERIOD_MINUTES, 1, 1440, logger::warning);
        scheduler.runTaskTimerAsynchronously(plugin, sweep, period, period);
    }

    /**
     * [메인, 비활성화 중] 끝나지 않은 거래의 ID·단계를 기다리지 않고 로컬 파일에 남긴다 (S9 H1·D1). DB와 콜백을 기다리지
     * 않는다. 이 시점 이후 결과 콜백(재료 차감 포함)은 실행되지 않으므로, 기록한 재료 상태는 다시 바뀌지 않는다.
     * 기록에 실패하면 그 거래들은 기존 점검·수동 복구(ECONOMY-DEC-013) 대상으로 남는다.
     */
    public void recordUnfinishedTransactions() {
        if (inFlight == null) {
            return;
        }
        var unfinished = inFlight.snapshot();
        if (unfinished.isEmpty()) {
            return;
        }
        try {
            var file = ledger.write(Clock.systemUTC().instant(), unfinished);
            plugin.getLogger().severe("끝나지 않은 경제 거래 " + unfinished.size() + "건을 종료 기록에 남겼습니다 (" + file.getFileName()
                    + "). 다음 시작 때 보류로 반영되며 관리자가 /shktx로 확인합니다: " + unfinished);
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "끝나지 않은 경제 거래를 종료 기록에 남기지 못했습니다. 이 거래들은 재료 차감 여부를"
                    + " 구분할 수 없어 수동 복구 대상입니다 (ECONOMY-DEC-013): " + unfinished, e);
        }
    }
}
