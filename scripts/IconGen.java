/**
 * SlizmTrans 图标生成器（一次性工具，改了视觉后重新运行即可）。
 *
 * 图形语言与应用 UI 同一套：终端深灰圆角方块（#1F2123 / 边 #3A3D42）上一个
 * 琥珀黄（#F2C14E）的终端提示符 ❯ 加光标块，即 "❯ _"。
 *
 * 用法（项目根目录）：
 *   java scripts/IconGen.java
 *
 * 输出：
 *   src/main/resources/icons/app-{16,24,32,48,64,128,256}.png  （托盘 / 窗口图标）
 *   src/main/resources/icons/app.ico                            （jpackage / 桌面快捷方式）
 */

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class IconGen {
    private static final Color BG = new Color(0x1F, 0x21, 0x23);
    private static final Color BORDER = new Color(0x3A, 0x3D, 0x42);
    private static final Color ACCENT = new Color(0xF2, 0xC1, 0x4E);
    private static final int[] SIZES = {16, 24, 32, 48, 64, 128, 256};

    public static void main(String[] args) throws Exception {
        Path outDir = Path.of("src", "main", "resources", "icons");
        Files.createDirectories(outDir);

        List<byte[]> icoEntries = new ArrayList<>();
        for (int size : SIZES) {
            BufferedImage icon = render(size);
            Path png = outDir.resolve("app-" + size + ".png");
            ImageIO.write(icon, "png", png.toFile());
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            ImageIO.write(icon, "png", buffer);
            icoEntries.add(buffer.toByteArray());
            System.out.println("wrote " + png);
        }

        Path ico = outDir.resolve("app.ico");
        try (OutputStream out = Files.newOutputStream(ico)) {
            writeIco(out, SIZES, icoEntries);
        }
        System.out.println("wrote " + ico);
    }

    /** 4 倍超采样再平滑缩小：小尺寸下圆角与斜线的边缘才不发毛。 */
    private static BufferedImage render(int size) {
        int scale = 4;
        int big = size * scale;
        BufferedImage canvas = new BufferedImage(big, big, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

        double s = big;
        double corner = s * 0.24;
        double borderWidth = Math.max(scale, s * 0.028);

        // 深灰圆角底 + 一圈更亮的灰边（终端窗口的描边感）
        g.setColor(BG);
        g.fill(new RoundRectangle2D.Double(0, 0, s, s, corner, corner));
        g.setColor(BORDER);
        g.setStroke(new BasicStroke((float) borderWidth));
        double inset = borderWidth / 2;
        g.draw(new RoundRectangle2D.Double(inset, inset, s - borderWidth, s - borderWidth,
                corner - inset, corner - inset));

        // ❯ 提示符：两段折线，圆头圆角
        g.setColor(ACCENT);
        g.setStroke(new BasicStroke((float) (s * 0.115), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D chevron = new Path2D.Double();
        chevron.moveTo(s * 0.28, s * 0.28);
        chevron.lineTo(s * 0.50, s * 0.50);
        chevron.lineTo(s * 0.28, s * 0.72);
        g.draw(chevron);

        // 光标块 _ ：提示符右侧偏下
        double cursorW = s * 0.24;
        double cursorH = s * 0.115;
        g.fill(new RoundRectangle2D.Double(s * 0.545, s * 0.72 - cursorH, cursorW, cursorH,
                cursorH * 0.5, cursorH * 0.5));

        g.dispose();

        BufferedImage result = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D rg = result.createGraphics();
        rg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        Image smooth = canvas.getScaledInstance(size, size, Image.SCALE_SMOOTH);
        rg.drawImage(smooth, 0, 0, null);
        rg.dispose();
        return result;
    }

    /** ICO 容器：目录 + 每尺寸一段 PNG 数据（Vista+ 支持 PNG 条目）。 */
    private static void writeIco(OutputStream out, int[] sizes, List<byte[]> pngs) throws IOException {
        int count = sizes.length;
        int headerSize = 6 + 16 * count;
        ByteBuffer header = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN);
        header.putShort((short) 0);      // reserved
        header.putShort((short) 1);      // type: icon
        header.putShort((short) count);

        int offset = headerSize;
        for (int i = 0; i < count; i++) {
            int size = sizes[i];
            byte[] png = pngs.get(i);
            header.put((byte) (size >= 256 ? 0 : size));  // 0 表示 256
            header.put((byte) (size >= 256 ? 0 : size));
            header.put((byte) 0);        // palette
            header.put((byte) 0);        // reserved
            header.putShort((short) 1);  // planes
            header.putShort((short) 32); // bpp
            header.putInt(png.length);
            header.putInt(offset);
            offset += png.length;
        }
        out.write(header.array());
        for (byte[] png : pngs) {
            out.write(png);
        }
    }
}
