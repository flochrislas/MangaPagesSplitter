package mangapagessplitter.ui;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.event.InputEvent;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.TransferHandler;

/**
 * Wraps a component's transfer handler to be told when data has been brought in:
 * a clipboard paste, a middle-click paste or a drop all go through it, whatever
 * their length, while typing does not. Everything else is left to the wrapped
 * handler, so copying, cutting and dragging out behave as before.
 */
final class ImportNotifier extends TransferHandler {

    private static final long serialVersionUID = 1L;

    private final TransferHandler delegate;
    private final transient Runnable onImport;

    /**
     * @param delegate the handler that does the work
     * @param onImport run after each successful import, on the thread that imported
     */
    ImportNotifier(TransferHandler delegate, Runnable onImport) {
        this.delegate = delegate;
        this.onImport = onImport;
    }

    @Override
    public boolean importData(TransferSupport support) {
        return imported(delegate.importData(support));
    }

    @Override
    public boolean importData(JComponent comp, Transferable t) {
        return imported(delegate.importData(comp, t));
    }

    private boolean imported(boolean done) {
        if (done) {
            onImport.run();
        }
        return done;
    }

    @Override
    public boolean canImport(TransferSupport support) {
        return delegate.canImport(support);
    }

    @Override
    public boolean canImport(JComponent comp, DataFlavor[] flavors) {
        return delegate.canImport(comp, flavors);
    }

    @Override
    public int getSourceActions(JComponent c) {
        return delegate.getSourceActions(c);
    }

    @Override
    public void exportToClipboard(JComponent comp, Clipboard clip, int action) {
        delegate.exportToClipboard(comp, clip, action);
    }

    @Override
    public void exportAsDrag(JComponent comp, InputEvent e, int action) {
        delegate.exportAsDrag(comp, e, action);
    }

    @Override
    public Icon getVisualRepresentation(Transferable t) {
        return delegate.getVisualRepresentation(t);
    }
}
