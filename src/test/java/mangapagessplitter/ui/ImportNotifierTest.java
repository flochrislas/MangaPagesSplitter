package mangapagessplitter.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JTextField;
import javax.swing.TransferHandler;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImportNotifierTest {

    private final AtomicInteger imports = new AtomicInteger();

    private JTextField field() {
        JTextField field = new JTextField();
        field.setTransferHandler(new ImportNotifier(field.getTransferHandler(), imports::incrementAndGet));
        return field;
    }

    @Test
    void importedTextOfAnyLengthIsReported() {
        JTextField field = field();
        // What a middle-click paste or a drop of a single character does.
        assertTrue(field.getTransferHandler().importData(field, new StringSelection(".")));
        assertEquals(".", field.getText());
        assertEquals(1, imports.get());

        field.setText("");
        assertTrue(field.getTransferHandler().importData(
                new TransferHandler.TransferSupport(field, new StringSelection("/some/folder"))));
        assertEquals("/some/folder", field.getText());
        assertEquals(2, imports.get());
    }

    @Test
    void typingAndProgrammaticChangesAreNotReported() {
        JTextField field = field();
        field.setText("/typed");
        field.replaceSelection("x");
        assertEquals(0, imports.get());
    }

    @Test
    void refusedDataIsNotReported() {
        JTextField field = field();
        Transferable image = new Transferable() {
            @Override public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[] {DataFlavor.imageFlavor}; }
            @Override public boolean isDataFlavorSupported(DataFlavor flavor) { return flavor.equals(DataFlavor.imageFlavor); }
            @Override public Object getTransferData(DataFlavor flavor) { return null; }
        };
        assertFalse(field.getTransferHandler().importData(field, image));
        assertEquals(0, imports.get());
        assertEquals("", field.getText());
    }

    @Test
    void copyingOutStillWorks() throws Exception {
        JTextField field = field();
        field.setText("/copied/path");
        field.selectAll();
        Clipboard clipboard = new Clipboard("test");
        field.getTransferHandler().exportToClipboard(field, clipboard, TransferHandler.COPY);
        assertEquals("/copied/path", clipboard.getData(DataFlavor.stringFlavor));
        assertEquals("/copied/path", field.getText());
        assertEquals(TransferHandler.COPY_OR_MOVE, field.getTransferHandler().getSourceActions(field));
        assertEquals(0, imports.get());
    }
}
