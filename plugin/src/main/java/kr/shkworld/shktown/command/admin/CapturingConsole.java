package kr.shkworld.shktown.command.admin;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;

import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/**
 * 콘솔 권한으로 명령을 실행하면서 그 명령이 보내는 문구를 가로채는 발신자 (프리셋 단계의 출력을 실행자에게 보여 주기 위함).
 * 콘솔로 인식되므로({@code instanceof ConsoleCommandSender}) 권한·"콘솔 전용" 검사와 운영 행위 기록의 실행자(console)는
 * 진짜 콘솔과 같다. 문구는 평문으로 바꿔 {@code sink}에 넘긴다. 메시지가 아닌 호출은 무시한다.
 *
 * <p>마인크래프트 기본 명령(Brigadier)은 서버의 진짜 콘솔을 발신자로 바꿔 쓰므로 그 출력은 가로채지 못하고 서버 로그에 남는다.
 */
final class CapturingConsole {
    private CapturingConsole() {}

    static ConsoleCommandSender create(Server server, Consumer<String> sink) {
        return (ConsoleCommandSender) Proxy.newProxyInstance(ConsoleCommandSender.class.getClassLoader(),
                new Class<?>[]{ConsoleCommandSender.class}, (proxy, method, args) -> {
                    var name = method.getName();
                    switch (name) {
                        case "getName" -> {
                            return "CONSOLE";
                        }
                        case "getServer" -> {
                            return server;
                        }
                        case "hasPermission", "isPermissionSet", "isOp" -> {
                            return true;
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        case "toString" -> {
                            return "CapturingConsole";
                        }
                        default -> {
                            // fall through to message handling
                        }
                    }
                    if (name.equals("sendMessage") || name.equals("sendPlainMessage") || name.equals("sendRichMessage")) {
                        if (args != null) {
                            for (var arg : args) {
                                capture(arg, sink);
                            }
                        }
                        return null;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static void capture(Object arg, Consumer<String> sink) {
        if (arg instanceof String text) {
            sink.accept(text);
        } else if (arg instanceof String[] lines) {
            for (var line : lines) {
                sink.accept(line);
            }
        } else if (arg instanceof Component component) {
            sink.accept(plain(component));
        }
    }

    /** Adventure 직렬화기 없이 글자만 이어 붙인다 (번역·키 입력 요소는 건너뛴다). */
    static String plain(Component component) {
        var out = new StringBuilder();
        append(component, out);
        return out.toString();
    }

    private static void append(Component component, StringBuilder out) {
        if (component instanceof TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> append(child, out));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        return 0;
    }
}
