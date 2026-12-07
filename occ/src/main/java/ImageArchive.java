import java.io.File;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import BusSystem.BusImage;

// ImageArchive
// Part of the concrete server. Saves every incoming image to disk:
//   ./storage/<busId>/TAG-YYYY-MM-DD-HH:MM:SS_<seq>.jpg
//   e.g. ./storage/7/CRITICAL-2026-12-07-14:05:33_42.jpg
//
// File name choices (document these in the report):
//   - the time is when the OCC received the image, so files sort in chronological order
//   - we add _<seq> (the bus's message number) because a bus can send several images in the
//     same second, and without it they would get the same name and overwrite each other
//   - the colons in the time are fine on Linux (the lab machines) but Windows doesn't allow them
public class ImageArchive {

    private String rootFolder;

    // folders we already created, so we don't ask the filesystem on every single image
    private Set<Integer> knownFolders = ConcurrentHashMap.newKeySet();

    // HH is the 24 hour clock
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH:mm:ss");

    public ImageArchive(String rootFolder) {
        this.rootFolder = rootFolder;
    }

    public void store(BusImage busImage) throws Exception {
        File folder = new File(rootFolder, String.valueOf(busImage.busId));

        // make ./storage/<busId>/ if it doesn't exist yet (only the first time we see this bus)
        if (!knownFolders.contains(busImage.busId)) {
            folder.mkdirs();
            knownFolders.add(busImage.busId);
        }

        String time = LocalDateTime.now().format(FORMAT);
        File imageFile = new File(folder, busImage.tag + "-" + time + "_" + busImage.seq + ".jpg");
        Files.write(imageFile.toPath(), busImage.image);
    }
}
