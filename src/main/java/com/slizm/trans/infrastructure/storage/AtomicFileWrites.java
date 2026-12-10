package com.slizm.trans.infrastructure.storage;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 配置与密钥文件的原子写入工具。
 *
 * <p>三处存储（设置、DPAPI 密钥、开发用明文密钥）此前各自手写「写临时文件 + move」，
 * 存在两个真实缺陷：</p>
 * <ol>
 *   <li>临时文件名固定为 {@code <file>.tmp}，并发保存会写同一个临时文件再互相 move，
 *       结果文件可能是交织/截断的内容（密钥丢失）。这里改为每次生成唯一临时名。</li>
 *   <li>{@code ATOMIC_MOVE} 在不支持原子移动的卷（OneDrive 重定向目录、部分网络盘）
 *       上抛 {@link AtomicMoveNotSupportedException}，导致保存彻底失败。这里自动回退为
 *       非原子的 {@code REPLACE_EXISTING}，宁可失去原子性也要能写进去。</li>
 * </ol>
 *
 * <p>同一目标路径的写入用锁串行化，避免并发保存互相踩踏。</p>
 */
public final class AtomicFileWrites {

    /** 每个目标路径一把锁：不同文件互不阻塞，同一文件串行写。 */
    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();

    private AtomicFileWrites() {
    }

    /** 把内容写到临时文件，由实现决定写入方式。 */
    @FunctionalInterface
    public interface WriteAction {
        void write(Path tempFile) throws IOException;
    }

    /**
     * 先写唯一临时文件，再原子（或回退）移动到目标路径。失败时删除临时文件，不留垃圾。
     *
     * @param target 目标文件（父目录不存在时自动创建）
     * @param action 写入临时文件的动作
     */
    public static void write(Path target, WriteAction action) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(action, "action");
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            throw new IOException("目标路径缺少父目录: " + target);
        }
        Files.createDirectories(parent);

        synchronized (lockFor(normalized)) {
            Path temp = Files.createTempFile(parent, normalized.getFileName() + ".", ".tmp");
            try {
                action.write(temp);
                moveIntoPlace(temp, normalized);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    private static Object lockFor(Path path) {
        return LOCKS.computeIfAbsent(path, key -> new Object());
    }

    private static void moveIntoPlace(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // 该卷不支持原子移动：降级为非原子替换，保证配置仍能落盘。
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
