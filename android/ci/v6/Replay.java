package app.umi.folio;

import java.awt.image.BufferedImage;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import kotlin.Unit;

/** Same compiled V6Core as Android. ImageIO only supplies ARGB; no text or boxes as input. */
public final class Replay {
    private static ByteBuffer map(Path path) {
        try (var channel = FileChannel.open(path, StandardOpenOption.READ)) {
            return channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
        } catch (java.io.IOException e) { throw new IllegalArgumentException(e); }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        String dictionary = Files.readString(dir.resolve("labels-v6.utf8"));
        for (int i = 1; i < args.length; i++) {
            BufferedImage image = ImageIO.read(Paths.get(args[i]).toFile());
            int w = image.getWidth(), h = image.getHeight();
            var strips = PaperKt.strips(new Box(0,0,w,h), PaperKt.TILE_PIXELS);
            Seam seam = new Seam();
            long clock = System.nanoTime();
            try (var engine = new V6Core(name -> map(dir.resolve(name)), dictionary)) {
                for (int j = 0; j < strips.size(); j++) {
                    Strip strip = strips.get(j);
                    if (strip.getSample() != 1) throw new IllegalArgumentException("Replay requires width <= 2600");
                    int t = strip.getEdge().getT(), height = strip.getEdge().getH();
                    int[] argb = image.getRGB(0, t, w, height, null, 0, w);
                    var detected = engine.run(argb, w, height, () -> Unit.INSTANCE);
                    List<Line> lines = new ArrayList<>();
                    for (Line row : detected) {
                        Box r = row.getBox();
                        boolean clipped = j > 0 && r.getT() <= 5 ||
                            j + 1 < strips.size() && r.getB() >= height - 5;
                        lines.add(new Line(row.getText(), new Box(r.getL(), t + r.getT(),
                                r.getR(), t + r.getB()), clipped, null));
                    }
                    seam.add(lines);
                }
            }
            var page = Reflow.INSTANCE.build(seam.getLines());
            System.out.println("@\t" + Paths.get(args[i]).getFileName() + "\t" + w + "\t" + h +
                "\t" + strips.size() + "\t" + (System.nanoTime() - clock) / 1_000_000);
            for (Line row : page.getLines()) {
                Box r = row.getBox();
                System.out.println(r.getL() + "\t" + r.getT() + "\t" + r.getR() + "\t" + r.getB() +
                    "\t" + row.getText());
            }
        }
    }
}
