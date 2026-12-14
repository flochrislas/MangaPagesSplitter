package mangapagessplitter.ui;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import mangapagessplitter.BatchOptions;
import mangapagessplitter.BatchProcessor;
import mangapagessplitter.BatchResult;
import mangapagessplitter.OutputFormat;
import mangapagessplitter.SplitMode;
import mangapagessplitter.ProcessingListener;
import mangapagessplitter.image.PageEncoder;

import javax.swing.*;
import javax.swing.border.*;
import javax.swing.text.*;
import java.awt.*;
import javax.swing.event.ChangeListener;
import java.awt.event.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.prefs.Preferences;

public final class MangaPagesSplitterUI extends JFrame implements ProcessingListener {
    /** JFrame is Serializable; the frame is never serialised, this only silences the lint. */
    private static final long serialVersionUID = 1L;

    // Main configuration objects
    private JTextField rootFolderField;
    private JButton browseButton;
    private JRadioButton autoDetectRadio, keepOriginalRadio, splitAllRadio;
    private JRadioButton japaneseRadio, westernRadio;
    private JRadioButton keepFilesRadio, deleteFilesRadio;
    private JCheckBox skipImagesCheckbox;
    private JSpinner skipStartSpinner, skipEndSpinner;
    private JCheckBox rotateWideImagesCheckbox;
    private JCheckBox flattenDirectoriesCheckbox;
    private JCheckBox customTitleCheckbox;
    private JTextField customTitleField;
    
    // Crop options
    private JSpinner cropLeftSpinner, cropRightSpinner, cropTopSpinner, cropBottomSpinner;
    private final java.util.List<JLabel> marginUnitLabels = new java.util.ArrayList<>();
    private int cropLeft = 0, cropRight = 0, cropTop = 0, cropBottom = 0;

    // Cropping mode: exactly one of the three radios is selected
    private JRadioButton noCropRadio, smartAutoCropRadio, manualCropRadio;
    private JSlider smartAutoCropSensitivitySlider;
    private JLabel sensitivityValueLabel;
    private boolean smartAutoCrop = false;
    private int smartAutoCropSensitivity = 5;
    
    // Resize options
    private static final int[] RESIZE_PRESETS = {1200, 1448, 1680, 1920, 2400};
    private static final String[] RESIZE_PRESET_HINTS = {
        "compact, phones", "6\" e-readers", "7\" e-readers", "8\" e-readers, tablets",
        "high quality, large tablets"};
    private static final int DEFAULT_RESIZE_HEIGHT = 1920;
    private JCheckBox resizeCheckbox;
    private JComboBox<Integer> resizeHeightCombo;
    private JLabel resizeUnitLabel;
    private JSpinner jpegQualitySpinner;
    private JCheckBox convertPngCheckbox;
    /** Last valid height typed or picked; what an invalid entry is reverted to. */
    private int resizeHeight = DEFAULT_RESIZE_HEIGHT;

    // Output format selection
    private JRadioButton cbzFormatRadio, cbrFormatRadio, zipFormatRadio, rarFormatRadio, folderFormatRadio;
    
    // Main layout containers, kept for size computations
    private JScrollPane optionsScrollPane;
    private JPanel rightPanel;
    private JSplitPane mainSplitPane;

    // UI components for feedback
    private JPanel inputListPanel;
    private JButton selectAllButton, selectNoneButton, refreshInputsButton;
    private JLabel selectionCountLabel;
    /** One checkbox per folder/archive of the root that the engine can process, keyed by file name. */
    private final Map<String, JCheckBox> inputCheckboxes = new LinkedHashMap<>();
    /** Names the user unchecked in the current root; survives a refresh of the list. */
    private final Set<String> uncheckedInputs = new HashSet<>();
    /** True while a batch runs: the checkboxes and selection buttons are disabled. */
    private boolean inputsLocked = false;
    /** True when the last attempt to read the root folder failed. */
    private boolean inputListingFailed = false;
    /** "Overwrite all" / "Skip all" answer for the current run; null while each collision is still asked. */
    private Boolean overwriteAnswerForRun = null;
    /** Names of unchecked items the user agreed to overwrite during the current run. */
    private final Set<String> overwritesAccepted = new HashSet<>();
    private JTextArea logArea;
    private JProgressBar progressBar;
    private JButton startButton;
    private JButton cancelButton;
    
    private SwingWorker<BatchResult, String> currentWorker = null;
    /** Result of the last run, also available when the worker was cancelled and get() would throw. */
    private volatile BatchResult lastResult = null;
    private JCheckBoxMenuItem darkThemeMenuItem;

    // Configuration values
    private SplitMode splitMode = SplitMode.WIDE_ONLY;
    private boolean isJapaneseManga = true;
    private boolean deleteOriginals = false;
    private int skipImagesFromStart = 0;
    private int skipImagesFromEnd = 0;
    private boolean rotateWideImages = false;
    private String rootFolder = "";
    private OutputFormat outputFormat = OutputFormat.CBZ;
    private boolean flattenDirectories = false;
    private boolean useCustomTitle = false;
    private String customTitle = "";

    // True once processing has started (or completed) for the current source folder.
    // While true, the log pane keeps showing the processing log instead of being
    // overwritten by the settings preview. Cleared when the user picks a new source.
    private boolean logShowsProcessingResults = false;
    
    public MangaPagesSplitterUI() {
        setTitle("Manga Pages Splitter");
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (isProcessing()) {
                    int choice = JOptionPane.showConfirmDialog(MangaPagesSplitterUI.this,
                            "Processing is still running. Quitting now may leave a half-written output.\n"
                            + "Cancel the processing and quit anyway?",
                            "Processing in progress", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                    if (choice != JOptionPane.YES_OPTION) {
                        return;
                    }
                    if (currentWorker != null) {
                        currentWorker.cancel(true);
                    }
                }
                dispose();
                System.exit(0);
            }
        });
        initComponents();
        createMenuBar();
        layoutComponents();
        wireEvents();
        updateInputFilesPane();
        updatePreview();
        fitToScreen();
    }

    /**
     * Sizes the window from its content: pack, cap to the usable screen area, and
     * derive a minimum size so the options column and the right panes stay usable.
     */
    private void fitToScreen() {
        pack();
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        Dimension packed = getSize();
        setSize(Math.min(packed.width, screen.width), Math.min(packed.height, screen.height));
        int minWidth = optionsScrollPane.getPreferredSize().width + rightPanel.getMinimumSize().width
            + mainSplitPane.getDividerSize() + getInsets().left + getInsets().right;
        int minHeight = Math.min(packed.height * 3 / 5, screen.height);
        setMinimumSize(new Dimension(Math.min(minWidth, screen.width), minHeight));
        setLocationRelativeTo(null);
    }
    
    private void createMenuBar() {
        JMenuBar menuBar = new JMenuBar();
        JMenu viewMenu = new JMenu("View");

        boolean isDark = Preferences.userRoot().node("MangaPagesSplitter")
                .getBoolean("darkTheme", true);
        darkThemeMenuItem = new JCheckBoxMenuItem("Dark Theme", isDark);
        darkThemeMenuItem.addActionListener(e -> {
            boolean dark = darkThemeMenuItem.isSelected();
            try {
                if (dark) {
                    UIManager.setLookAndFeel(new FlatDarkLaf());
                } else {
                    UIManager.setLookAndFeel(new FlatLightLaf());
                }
                FlatLaf.updateUI();
            } catch (Exception ex) {
                ex.printStackTrace();
            }
            Preferences.userRoot().node("MangaPagesSplitter")
                    .putBoolean("darkTheme", dark);
            updateInputFilesPane();
        });
        viewMenu.add(darkThemeMenuItem);
        menuBar.add(viewMenu);
        setJMenuBar(menuBar);
    }

    private boolean isDarkTheme() {
        return UIManager.getLookAndFeel() instanceof FlatDarkLaf;
    }

    private String getProcessableColor() {
        return isDarkTheme() ? "#73c936" : "#006400";
    }

    private String getIgnoredColor() {
        return isDarkTheme() ? "#8c8c8c" : "#808080";
    }

    private String getErrorColor() {
        return isDarkTheme() ? "#ff6b6b" : "#cc0000";
    }

    private void initComponents() {
        // Root folder selection
        rootFolderField = new JTextField(30);
        browseButton = new JButton("Browse...");
        flattenDirectoriesCheckbox = new JCheckBox("Flatten directory tree (one output file per sub-folder)");
        customTitleCheckbox = new JCheckBox("Custom output title");
        customTitleField = new JTextField(18);
        customTitleField.setEnabled(false);
        ((AbstractDocument) customTitleField.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr) throws BadLocationException {
                if (string != null) super.insertString(fb, offset, sanitizeForFilename(string), attr);
            }
            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) throws BadLocationException {
                if (text != null) super.replace(fb, offset, length, sanitizeForFilename(text), attrs);
            }
        });
        
        // Splitting options
        ButtonGroup splitGroup = new ButtonGroup();
        autoDetectRadio = new JRadioButton("Only split wide images (smart)", true);
        keepOriginalRadio = new JRadioButton("No split at all");
        splitAllRadio = new JRadioButton("Split all images in half");
        splitGroup.add(autoDetectRadio);
        splitGroup.add(keepOriginalRadio);
        splitGroup.add(splitAllRadio);
        
        // Reading direction options
        ButtonGroup directionGroup = new ButtonGroup();
        japaneseRadio = new JRadioButton("Japanese style (right to left) [mangas]", true);
        westernRadio = new JRadioButton("Western style (left to right) [comics]");
        directionGroup.add(japaneseRadio);
        directionGroup.add(westernRadio);
        
        // Skip images options
        skipImagesCheckbox = new JCheckBox("Skip splitting certain images");
        skipStartSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 100, 1));
        skipEndSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 100, 1));
        skipStartSpinner.setEnabled(false);
        skipEndSpinner.setEnabled(false);
        
        // Rotation option
        rotateWideImagesCheckbox = new JCheckBox("Rotate wide images 90° clockwise");
        
        // Resize options
        resizeCheckbox = new JCheckBox("Resize pages taller than");
        resizeCheckbox.setToolTipText(
            "<html>Shrinks every page that is taller than the chosen height, keeping its proportions.<br>"
            + "Smaller pages are never enlarged. Applied last, after cropping, splitting and rotation.</html>");
        Integer[] presets = new Integer[RESIZE_PRESETS.length];
        for (int i = 0; i < presets.length; i++) {
            presets[i] = RESIZE_PRESETS[i];
        }
        resizeHeightCombo = new JComboBox<>(presets);
        resizeHeightCombo.setEditable(true);
        resizeHeightCombo.setSelectedItem(DEFAULT_RESIZE_HEIGHT);
        resizeHeightCombo.setEnabled(false);
        resizeHeightCombo.setToolTipText("Pick a common page height or type one ("
            + BatchOptions.MIN_RESIZE_HEIGHT + " to " + BatchOptions.MAX_RESIZE_HEIGHT + " pixels).");
        resizeHeightCombo.setRenderer(new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                for (int i = 0; i < RESIZE_PRESETS.length; i++) {
                    if (value instanceof Integer height && height == RESIZE_PRESETS[i]) {
                        setText(height + " px  (" + RESIZE_PRESET_HINTS[i] + ")");
                    }
                }
                return this;
            }
        });
        resizeUnitLabel = new JLabel("px");
        resizeUnitLabel.setEnabled(false);
        jpegQualitySpinner = new JSpinner(new SpinnerNumberModel(PageEncoder.DEFAULT_JPEG_QUALITY,
            PageEncoder.MIN_JPEG_QUALITY, PageEncoder.MAX_JPEG_QUALITY, 1));
        setSpinnerColumns(jpegQualitySpinner, 3);
        jpegQualitySpinner.setToolTipText(
            "Quality of every JPEG page that is rewritten (resized, cropped, split, rotated or converted).");
        convertPngCheckbox = new JCheckBox("Convert PNG pages to JPEG");
        convertPngCheckbox.setToolTipText(
            "<html>Writes PNG pages as JPEG at the quality below: much smaller, but lossy.<br>"
            + "Transparent areas become white.</html>");

        // File deletion options
        ButtonGroup deletionGroup = new ButtonGroup();
        keepFilesRadio = new JRadioButton("Keep input files", true);
        deleteFilesRadio = new JRadioButton("Delete input files after processing");
        deletionGroup.add(keepFilesRadio);
        deletionGroup.add(deleteFilesRadio);
        
        // Crop options
        cropLeftSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 1000, 1));
        cropRightSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 1000, 1));
        cropTopSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 1000, 1));
        cropBottomSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 1000, 1));
        for (JSpinner spinner : new JSpinner[] {cropLeftSpinner, cropRightSpinner, cropTopSpinner, cropBottomSpinner,
                                                skipStartSpinner, skipEndSpinner}) {
            setSpinnerColumns(spinner, 4);
        }
        // "No cropping" is the default mode, so the manual spinners start disabled
        cropLeftSpinner.setEnabled(false);
        cropRightSpinner.setEnabled(false);
        cropTopSpinner.setEnabled(false);
        cropBottomSpinner.setEnabled(false);

        // Cropping mode
        ButtonGroup cropModeGroup = new ButtonGroup();
        noCropRadio = new JRadioButton("No cropping", true);
        smartAutoCropRadio = new JRadioButton("Smart autocrop");
        smartAutoCropRadio.setToolTipText(
            "<html>Detects uniform white/black scan borders around a page and trims them.<br>"
            + "For landscape double-page spreads it also detects the spine so the split<br>"
            + "cut lands exactly on the seam instead of at width / 2.</html>");
        manualCropRadio = new JRadioButton("Manual margins");
        manualCropRadio.setToolTipText("Remove a fixed number of pixels from each edge of every image.");
        cropModeGroup.add(noCropRadio);
        cropModeGroup.add(smartAutoCropRadio);
        cropModeGroup.add(manualCropRadio);

        smartAutoCropSensitivitySlider = new JSlider(1, 10, 5);
        smartAutoCropSensitivitySlider.setMajorTickSpacing(1);
        smartAutoCropSensitivitySlider.setSnapToTicks(true);
        smartAutoCropSensitivitySlider.setPaintTicks(false);
        // Let the row decide the width; the default preferred width would widen the whole column.
        smartAutoCropSensitivitySlider.setPreferredSize(smartAutoCropSensitivitySlider.getMinimumSize());
        smartAutoCropSensitivitySlider.setEnabled(false);
        smartAutoCropSensitivitySlider.setToolTipText(
            "Sensitivity: 1 = conservative (only trims very clean margins), 10 = aggressive.");
        sensitivityValueLabel = new JLabel("5");
        sensitivityValueLabel.setEnabled(false);
        
        // Output format options
        ButtonGroup formatGroup = new ButtonGroup();
        cbzFormatRadio = new JRadioButton("CBZ (Comic Book ZIP)", true);
        cbrFormatRadio = new JRadioButton("CBR (Comic Book RAR)");
        zipFormatRadio = new JRadioButton("ZIP archive");
        rarFormatRadio = new JRadioButton("RAR archive");
        folderFormatRadio = new JRadioButton("Folder with images (no archive)");
        formatGroup.add(cbzFormatRadio);
        formatGroup.add(cbrFormatRadio);
        formatGroup.add(zipFormatRadio);
        formatGroup.add(rarFormatRadio);
        formatGroup.add(folderFormatRadio);
        
        // Input files: a checkbox per folder/archive, built by updateInputFilesPane()
        inputListPanel = new JPanel();
        inputListPanel.setLayout(new BoxLayout(inputListPanel, BoxLayout.Y_AXIS));
        inputListPanel.setBorder(new EmptyBorder(4, 6, 4, 6));
        selectAllButton = new JButton("Select all");
        selectNoneButton = new JButton("Select none");
        refreshInputsButton = new JButton("Refresh");
        refreshInputsButton.setToolTipText("Re-read the folder, e.g. after adding or removing files.");
        selectionCountLabel = new JLabel(" ");
        
        // Log area
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        
        // Control buttons
        startButton = new JButton("Start Processing");
        cancelButton = new JButton("Cancel");
        cancelButton.setEnabled(false);
        
        // Progress bar
        progressBar = new JProgressBar();
        progressBar.setStringPainted(true);
        progressBar.setString("Ready");
    }
    
    private void layoutComponents() {
        setLayout(new BorderLayout());

        // North: source folder. The location field takes all the spare width.
        JPanel northPanel = new JPanel(new GridBagLayout());
        northPanel.setBorder(BorderFactory.createCompoundBorder(
            new EmptyBorder(8, 10, 5, 10),
            BorderFactory.createTitledBorder(BorderFactory.createEtchedBorder(), "Input")));
        GridBagConstraints n = new GridBagConstraints();
        n.insets = new Insets(2, 4, 2, 4);
        n.anchor = GridBagConstraints.WEST;
        n.gridy = 0;
        n.gridx = 0;
        northPanel.add(new JLabel("Location:"), n);
        n.gridx = 1;
        n.weightx = 1;
        n.fill = GridBagConstraints.HORIZONTAL;
        northPanel.add(rootFolderField, n);
        n.gridx = 2;
        n.weightx = 0;
        n.fill = GridBagConstraints.NONE;
        northPanel.add(browseButton, n);
        n.gridy = 1;
        n.gridx = 0;
        n.gridwidth = 3;
        northPanel.add(flattenDirectoriesCheckbox, n);
        add(northPanel, BorderLayout.NORTH);

        // Options column: content-sized sections, scrollable when the window is short.
        JPanel optionsPanel = new JPanel(new GridBagLayout());
        optionsPanel.setBorder(new EmptyBorder(0, 0, 0, 4));
        GridBagConstraints o = new GridBagConstraints();
        o.gridx = 0;
        o.weightx = 1;
        o.fill = GridBagConstraints.HORIZONTAL;
        o.insets = new Insets(0, 0, 8, 0);
        JPanel[] sections = {
            createCropSection(),
            createSplitSection(),
            createDirectionSection(),
            createExceptionsSection(),
            createRotationSection(),
            createResizeSection(),
            createDeletionSection(),
            createNamingSection(),
            createOutputFormatSection()
        };
        for (int i = 0; i < sections.length; i++) {
            o.gridy = i;
            optionsPanel.add(sections[i], o);
        }
        o.gridy = sections.length;
        o.weighty = 1;
        o.fill = GridBagConstraints.BOTH;
        o.insets = new Insets(0, 0, 0, 0);
        optionsPanel.add(Box.createGlue(), o);

        optionsScrollPane = new JScrollPane(optionsPanel,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        optionsScrollPane.setBorder(new EmptyBorder(0, 10, 0, 0));
        optionsScrollPane.getVerticalScrollBar().setUnitIncrement(16);
        // Reserve room for the scroll bar so it never steals width from the sections.
        Dimension optionsPref = optionsScrollPane.getPreferredSize();
        optionsPref.width += optionsScrollPane.getVerticalScrollBar().getPreferredSize().width;
        optionsScrollPane.setPreferredSize(optionsPref);
        optionsScrollPane.setMinimumSize(new Dimension(optionsPref.width, 0));

        // Right side: input files above the process log, both stretch.
        JPanel inputFilesPanel = createSectionPanel("Input Files");
        inputFilesPanel.setLayout(new BorderLayout());
        JPanel selectionBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        selectionBar.add(selectAllButton);
        selectionBar.add(selectNoneButton);
        selectionBar.add(refreshInputsButton);
        selectionBar.add(selectionCountLabel);
        inputFilesPanel.add(selectionBar, BorderLayout.NORTH);
        // Rows keep their natural height at the top instead of being stretched.
        JPanel inputListHolder = new JPanel(new BorderLayout());
        inputListHolder.add(inputListPanel, BorderLayout.NORTH);
        JScrollPane inputFilesScroll = new JScrollPane(inputListHolder);
        inputFilesScroll.getVerticalScrollBar().setUnitIncrement(16);
        inputFilesScroll.setMinimumSize(minimumTextPaneSize(inputListPanel, 4));
        inputFilesScroll.setPreferredSize(minimumTextPaneSize(inputListPanel, 8));
        inputFilesPanel.add(inputFilesScroll, BorderLayout.CENTER);

        JPanel logPanel = createSectionPanel("Process");
        logPanel.setLayout(new BorderLayout());
        JScrollPane logScrollPane = new JScrollPane(logArea);
        logScrollPane.setMinimumSize(minimumTextPaneSize(logArea, 4));
        logPanel.add(logScrollPane, BorderLayout.CENTER);

        JSplitPane rightSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, inputFilesPanel, logPanel);
        rightSplit.setResizeWeight(0.3);
        rightSplit.setContinuousLayout(true);
        rightSplit.setBorder(null);

        rightPanel = new JPanel(new BorderLayout());
        rightPanel.setBorder(new EmptyBorder(0, 4, 0, 10));
        rightPanel.add(rightSplit, BorderLayout.CENTER);
        // The log is the reason the window exists: give it room to show a full preview line.
        FontMetrics logMetrics = logArea.getFontMetrics(logArea.getFont());
        int logColumns = 80;
        rightPanel.setMinimumSize(new Dimension(logMetrics.charWidth('m') * logColumns / 2, 0));
        rightPanel.setPreferredSize(new Dimension(logMetrics.charWidth('m') * logColumns,
            optionsPanel.getPreferredSize().height));

        mainSplitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, optionsScrollPane, rightPanel);
        mainSplitPane.setResizeWeight(0);
        mainSplitPane.setContinuousLayout(true);
        mainSplitPane.setBorder(new EmptyBorder(5, 0, 5, 0));
        mainSplitPane.setDividerLocation(optionsPref.width + 10);
        add(mainSplitPane, BorderLayout.CENTER);

        // South: progress bar and buttons.
        JPanel southPanel = new JPanel(new BorderLayout());
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttonPanel.add(cancelButton);
        buttonPanel.add(startButton);
        southPanel.add(buttonPanel, BorderLayout.EAST);
        southPanel.add(progressBar, BorderLayout.CENTER);
        southPanel.setBorder(new EmptyBorder(5, 10, 10, 10));
        add(southPanel, BorderLayout.SOUTH);
    }

    private JPanel createSplitSection() {
        JPanel section = createSectionPanel("Image Splitting Options");
        addRow(section, autoDetectRadio);
        addRow(section, keepOriginalRadio);
        addRow(section, splitAllRadio);
        return section;
    }

    private JPanel createDirectionSection() {
        JPanel section = createSectionPanel("Reading Direction");
        addRow(section, japaneseRadio);
        addRow(section, westernRadio);
        return section;
    }

    private JPanel createExceptionsSection() {
        JPanel section = createSectionPanel("Auto-split Exceptions");
        addRow(section, skipImagesCheckbox);
        JPanel grid = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(1, 0, 1, 6);
        c.gridy = 0;
        c.gridx = 0;
        grid.add(new JLabel("Skip from start:"), c);
        c.gridx = 1;
        grid.add(skipStartSpinner, c);
        c.gridy = 1;
        c.gridx = 0;
        grid.add(new JLabel("Skip from end:"), c);
        c.gridx = 1;
        grid.add(skipEndSpinner, c);
        c.gridx = 2;
        c.weightx = 1;
        grid.add(Box.createGlue(), c);
        addIndentedRow(section, grid);
        return section;
    }

    private JPanel createRotationSection() {
        JPanel section = createSectionPanel("Image Rotation");
        addRow(section, rotateWideImagesCheckbox);
        return section;
    }

    private JPanel createResizeSection() {
        JPanel section = createSectionPanel("Image Resizing");
        JPanel heightRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        heightRow.add(resizeCheckbox);
        heightRow.add(Box.createHorizontalStrut(4));
        heightRow.add(resizeHeightCombo);
        heightRow.add(Box.createHorizontalStrut(4));
        heightRow.add(resizeUnitLabel);
        addRow(section, heightRow);
        addRow(section, convertPngCheckbox);
        JPanel qualityRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        qualityRow.add(Box.createHorizontalStrut(4));
        qualityRow.add(new JLabel("JPEG quality (all rewritten pages):"));
        qualityRow.add(Box.createHorizontalStrut(6));
        qualityRow.add(jpegQualitySpinner);
        qualityRow.add(Box.createHorizontalStrut(4));
        qualityRow.add(new JLabel("%"));
        addRow(section, qualityRow);
        return section;
    }

    /**
     * Reads the height typed or picked in the list. An entry that is not a whole
     * number within the accepted range is replaced by the last valid height.
     */
    private int readResizeHeight() {
        Object entry = resizeHeightCombo.getEditor().getItem();
        try {
            int value = Integer.parseInt(String.valueOf(entry).trim());
            if (value >= BatchOptions.MIN_RESIZE_HEIGHT && value <= BatchOptions.MAX_RESIZE_HEIGHT) {
                resizeHeight = value;
            }
        } catch (NumberFormatException e) {
            // Not a number: keep the last valid height.
        }
        if (!String.valueOf(resizeHeight).equals(String.valueOf(entry))) {
            // Both calls: selecting the value already selected would leave the typed text in place.
            resizeHeightCombo.setSelectedItem(resizeHeight);
            resizeHeightCombo.getEditor().setItem(resizeHeight);
        }
        return resizeHeight;
    }

    private JPanel createDeletionSection() {
        JPanel section = createSectionPanel("Input Files Handling");
        addRow(section, keepFilesRadio);
        addRow(section, deleteFilesRadio);
        return section;
    }

    private JPanel createNamingSection() {
        JPanel section = createSectionPanel("Output Naming");
        addRow(section, customTitleCheckbox);
        JPanel titleRow = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, 0, 0, 6);
        c.gridx = 0;
        titleRow.add(new JLabel("Title:"), c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, 0, 0);
        titleRow.add(customTitleField, c);
        addIndentedRow(section, titleRow);
        JLabel namingHintLabel = new JLabel("Folder number is appended automatically");
        namingHintLabel.setFont(smallFont(Font.ITALIC));
        addIndentedRow(section, namingHintLabel);
        return section;
    }

    private JPanel createOutputFormatSection() {
        JPanel section = createSectionPanel("Output Format");
        addRow(section, cbzFormatRadio);
        addRow(section, cbrFormatRadio);
        addRow(section, zipFormatRadio);
        addRow(section, rarFormatRadio);
        addRow(section, folderFormatRadio);
        return section;
    }

    /**
     * A titled section that stretches horizontally to its column but never
     * vertically beyond its content. Rows are added with {@link #addRow}.
     */
    private JPanel createSectionPanel(String title) {
        JPanel panel = new JPanel(new GridBagLayout()) {
            private static final long serialVersionUID = 1L;
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        panel.setBorder(BorderFactory.createTitledBorder(BorderFactory.createEtchedBorder(), title));
        panel.setAlignmentX(LEFT_ALIGNMENT);
        return panel;
    }

    /** Adds one full-width row to a section built by {@link #createSectionPanel}. */
    private void addRow(JPanel section, Component row) {
        addRow(section, row, 4);
    }

    /** Adds a row indented under a checkbox or radio (aligned with its text). */
    private void addIndentedRow(JPanel section, Component row) {
        addRow(section, row, 26);
    }

    private void addRow(JPanel section, Component row, int leftInset) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = section.getComponentCount();
        c.weightx = 1;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, leftInset, 2, 8);
        section.add(row, c);
    }

    private static void setSpinnerColumns(JSpinner spinner, int columns) {
        if (spinner.getEditor() instanceof JSpinner.DefaultEditor editor) {
            editor.getTextField().setColumns(columns);
        }
    }

    private Font smallFont(int style) {
        Font base = UIManager.getFont("Label.font");
        return base.deriveFont(style, Math.max(9f, base.getSize2D() - 2f));
    }

    /** Minimum size of a scroll pane around a text component: a few lines high, any width. */
    private static Dimension minimumTextPaneSize(JComponent text, int lines) {
        FontMetrics fm = text.getFontMetrics(text.getFont());
        return new Dimension(0, fm.getHeight() * lines + 8);
    }

    /**
     * Builds the "Image Cropping" section: three exclusive modes, each with its
     * own controls indented underneath.
     */
    private JPanel createCropSection() {
        JPanel section = createSectionPanel("Image Cropping");
        section.setToolTipText("Cropping is applied to every image before splitting.");
        addRow(section, noCropRadio);
        addRow(section, smartAutoCropRadio);
        addIndentedRow(section, createSensitivityRow());
        addRow(section, manualCropRadio);
        addIndentedRow(section, createMarginsCross());
        return section;
    }

    /** "Sensitivity" caption, then Conservative - slider - Aggressive, then the current value. */
    private JPanel createSensitivityRow() {
        JPanel row = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, 0, 0, 4);

        c.gridx = 0;
        c.gridy = 0;
        c.gridwidth = 4;
        row.add(new JLabel("Sensitivity"), c);

        JLabel lo = new JLabel("Conservative");
        lo.setFont(smallFont(Font.PLAIN));
        JLabel hi = new JLabel("Aggressive");
        hi.setFont(smallFont(Font.PLAIN));

        c.gridy = 1;
        c.gridwidth = 1;
        c.gridx = 0;
        row.add(lo, c);
        c.gridx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        row.add(smartAutoCropSensitivitySlider, c);
        c.gridx = 2;
        c.fill = GridBagConstraints.NONE;
        c.weightx = 0;
        row.add(hi, c);
        c.gridx = 3;
        c.insets = new Insets(0, 6, 0, 0);
        sensitivityValueLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        FontMetrics fm = sensitivityValueLabel.getFontMetrics(sensitivityValueLabel.getFont());
        sensitivityValueLabel.setPreferredSize(new Dimension(fm.stringWidth("10"), fm.getHeight()));
        row.add(sensitivityValueLabel, c);
        return row;
    }

    /** Top / Left Right / Bottom spinners arranged like the edges they crop. */
    private JPanel createMarginsCross() {
        JPanel cross = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();

        c.gridy = 0;
        c.gridx = 0;
        c.gridwidth = 2;
        c.anchor = GridBagConstraints.CENTER;
        cross.add(createMarginCell("Top", cropTopSpinner), c);

        c.gridy = 1;
        c.gridwidth = 1;
        c.gridx = 0;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, 0, 0, 8);
        cross.add(createMarginCell("Left", cropLeftSpinner), c);
        c.gridx = 1;
        c.anchor = GridBagConstraints.EAST;
        c.insets = new Insets(0, 0, 0, 0);
        cross.add(createMarginCell("Right", cropRightSpinner), c);

        c.gridy = 2;
        c.gridx = 0;
        c.gridwidth = 2;
        c.anchor = GridBagConstraints.CENTER;
        cross.add(createMarginCell("Bottom", cropBottomSpinner), c);
        return cross;
    }

    private JPanel createMarginCell(String name, JSpinner spinner) {
        JPanel cell = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        JLabel label = new JLabel(name + ":");
        label.setLabelFor(spinner);
        JLabel unit = new JLabel("px");
        unit.setEnabled(spinner.isEnabled());
        marginUnitLabels.add(unit);
        cell.add(label);
        cell.add(spinner);
        cell.add(unit);
        return cell;
    }

    private void wireEvents() {
        flattenDirectoriesCheckbox.addActionListener(e -> {
            flattenDirectories = flattenDirectoriesCheckbox.isSelected();
            if (!rootFolder.isEmpty()) {
                updateInputFilesPane();
            }
            updatePreview();
        });

        customTitleCheckbox.addActionListener(e -> {
            useCustomTitle = customTitleCheckbox.isSelected();
            customTitleField.setEnabled(useCustomTitle);
            updatePreview();
        });

        customTitleField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { customTitle = customTitleField.getText(); updatePreview(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { customTitle = customTitleField.getText(); updatePreview(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { customTitle = customTitleField.getText(); updatePreview(); }
        });

        // Folder selection - update to refresh input files panel
        browseButton.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle("Select Root Directory for Manga Processing");
            if (!rootFolder.isEmpty()) {
                chooser.setCurrentDirectory(new File(rootFolder));
            }
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                setRootFolder(chooser.getSelectedFile().getAbsolutePath());
                rootFolderField.setForeground(UIManager.getColor("TextField.foreground"));
                rootFolderField.setText(rootFolder);
                // New source folder: drop the stale run log so updatePreview() can
                // show the settings preview for the freshly selected input again.
                logShowsProcessingResults = false;
                updateInputFilesPane();
                updatePreview();
            }
        });

        selectAllButton.addActionListener(e -> setAllInputsSelected(true));
        selectNoneButton.addActionListener(e -> setAllInputsSelected(false));
        refreshInputsButton.addActionListener(e -> {
            updateInputFilesPane();
            updatePreview();
        });

        rootFolderField.addActionListener(e -> applyFolderFieldPath(true));
        rootFolderField.addFocusListener(new FocusAdapter() {
            @Override public void focusLost(FocusEvent e) { applyFolderFieldPath(true); }
        });
        // A pasted or dropped path is complete as it arrives: load it without waiting for
        // Enter. Typed text is applied on Enter or on leaving the field. The path is applied
        // once the transfer is over, and stays quiet if the text is not a folder (yet).
        rootFolderField.setTransferHandler(new ImportNotifier(rootFolderField.getTransferHandler(),
            () -> SwingUtilities.invokeLater(() -> applyFolderFieldPath(false))));
        // Clicking a label or an empty area does not move the keyboard focus, so the
        // field would keep an unapplied path: any click elsewhere in the window applies it.
        Toolkit.getDefaultToolkit().addAWTEventListener(event -> {
            if (event.getID() == MouseEvent.MOUSE_PRESSED && event.getSource() instanceof Component clicked
                    && clicked != rootFolderField && rootFolderField.isFocusOwner()
                    && (clicked == this || SwingUtilities.getWindowAncestor(clicked) == this)) {
                applyFolderFieldPath(true);
            }
        }, AWTEvent.MOUSE_EVENT_MASK);
        
        // Splitting option changes
        ActionListener splitListener = e -> {
            if (autoDetectRadio.isSelected()) {
                splitMode = SplitMode.WIDE_ONLY;
                setDirectionPanelEnabled(true);
                setExceptionsPanelEnabled(true);
                setRotationPanelEnabled(true);
            } else if (keepOriginalRadio.isSelected()) {
                splitMode = SplitMode.NEVER;
                setDirectionPanelEnabled(false);
                setExceptionsPanelEnabled(false);
                setRotationPanelEnabled(true);
            } else if (splitAllRadio.isSelected()) {
                splitMode = SplitMode.ALL;
                setDirectionPanelEnabled(true);
                setExceptionsPanelEnabled(true);
                // Only enable rotation if we have exceptions
                setRotationPanelEnabled(skipImagesCheckbox.isSelected());
            }
            updatePreview();
        };
        
        autoDetectRadio.addActionListener(splitListener);
        keepOriginalRadio.addActionListener(splitListener);
        splitAllRadio.addActionListener(splitListener);
        
        // Reading direction changes
        japaneseRadio.addActionListener(e -> {
            isJapaneseManga = true;
            updatePreview();
        });
        
        westernRadio.addActionListener(e -> {
            isJapaneseManga = false;
            updatePreview();
        });
        
        // Skip images checkbox
        skipImagesCheckbox.addActionListener(e -> {
            boolean enabled = skipImagesCheckbox.isSelected();
            updateSkipComponentsEnabled(enabled);
            
            // If in "split all" mode, enable/disable rotation based on skip checkbox
            if (splitAllRadio.isSelected()) {
                setRotationPanelEnabled(enabled);
            }
            
            updatePreview();
        });
        
        // Skip spinner changes
        ChangeListener skipListener = e -> {
            if (skipImagesCheckbox.isSelected()) {
                skipImagesFromStart = (Integer) skipStartSpinner.getValue();
                skipImagesFromEnd = (Integer) skipEndSpinner.getValue();
                updatePreview();
            }
        };
        
        skipStartSpinner.addChangeListener(skipListener);
        skipEndSpinner.addChangeListener(skipListener);
        
        // Rotation checkbox
        rotateWideImagesCheckbox.addActionListener(e -> {
            rotateWideImages = rotateWideImagesCheckbox.isSelected();
            updatePreview();
        });
        
        // Resize options
        resizeCheckbox.addActionListener(e -> {
            resizeHeightCombo.setEnabled(resizeCheckbox.isSelected());
            resizeUnitLabel.setEnabled(resizeCheckbox.isSelected());
            updatePreview();
        });
        // Fires when a preset is picked and when a typed height is committed with Enter.
        resizeHeightCombo.addActionListener(e -> {
            readResizeHeight();
            updatePreview();
        });
        resizeHeightCombo.getEditor().getEditorComponent().addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                readResizeHeight();
                updatePreview();
            }
        });
        jpegQualitySpinner.addChangeListener(e -> updatePreview());
        convertPngCheckbox.addActionListener(e -> updatePreview());

        // File deletion options
        keepFilesRadio.addActionListener(e -> {
            deleteOriginals = false;
            updatePreview();
        });
        
        deleteFilesRadio.addActionListener(e -> {
            deleteOriginals = true;
            updatePreview();
        });
        
        // Output format selection
        ActionListener formatListener = e -> {
            if (cbzFormatRadio.isSelected()) {
                outputFormat = OutputFormat.CBZ;
            } else if (cbrFormatRadio.isSelected()) {
                outputFormat = OutputFormat.CBR;
            } else if (zipFormatRadio.isSelected()) {
                outputFormat = OutputFormat.ZIP;
            } else if (rarFormatRadio.isSelected()) {
                outputFormat = OutputFormat.RAR;
            } else if (folderFormatRadio.isSelected()) {
                outputFormat = OutputFormat.FOLDER;
            }
            updatePreview();
        };
        
        cbzFormatRadio.addActionListener(formatListener);
        cbrFormatRadio.addActionListener(formatListener);
        zipFormatRadio.addActionListener(formatListener);
        rarFormatRadio.addActionListener(formatListener);
        folderFormatRadio.addActionListener(formatListener);
        
        // Start button - update to clear preview text and show only logs
        startButton.addActionListener(e -> {
            if (rootFolder.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                    "Please select a root folder first!",
                    "Missing Information",
                    JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (inputCheckboxes.isEmpty()) {
                // The list may be stale (folder filled after it was read): look again, but
                // never process what the user has not seen listed.
                updateInputFilesPane();
                updatePreview();
                if (!inputCheckboxes.isEmpty()) {
                    JOptionPane.showMessageDialog(this,
                        "The folder content has changed and the Input Files list was refreshed.\n"
                        + "Review the selection, then click Start Processing again.",
                        "Input files refreshed",
                        JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
            }
            if (selectedInputNames().isEmpty()) {
                JOptionPane.showMessageDialog(this,
                    inputListingFailed
                        ? "The selected location could not be read. See the Input Files pane."
                        : inputCheckboxes.isEmpty()
                        ? "No folder or archive to process was found in the selected location."
                        : "Nothing is selected. Check at least one folder or archive in the Input Files list.",
                    "Nothing to process",
                    JOptionPane.WARNING_MESSAGE);
                return;
            }

            clearLog(); // Clear log area including preview text
            startProcessing();
        });
        
        // Cancel button
        cancelButton.addActionListener(e -> {
            if (currentWorker != null && !currentWorker.isDone()) {
                // The engine polls the flag and stops at the next safe point; Start stays
                // disabled until engineStopped() confirms no file operation is running.
                currentWorker.cancel(true);
                cancelButton.setEnabled(false);
                appendToLog("Cancelling... waiting for the current operation to stop.");
            }
        });
        
        // Crop spinner changes
        ChangeListener cropListener = e -> {
            cropLeft = (Integer) cropLeftSpinner.getValue();
            cropRight = (Integer) cropRightSpinner.getValue();
            cropTop = (Integer) cropTopSpinner.getValue();
            cropBottom = (Integer) cropBottomSpinner.getValue();
            updatePreview();
        };
        
        cropLeftSpinner.addChangeListener(cropListener);
        cropRightSpinner.addChangeListener(cropListener);
        cropTopSpinner.addChangeListener(cropListener);
        cropBottomSpinner.addChangeListener(cropListener);

        // Cropping mode
        ActionListener cropModeListener = e -> applyCropMode();
        noCropRadio.addActionListener(cropModeListener);
        smartAutoCropRadio.addActionListener(cropModeListener);
        manualCropRadio.addActionListener(cropModeListener);
        smartAutoCropSensitivitySlider.addChangeListener(e -> {
            smartAutoCropSensitivity = smartAutoCropSensitivitySlider.getValue();
            sensitivityValueLabel.setText(Integer.toString(smartAutoCropSensitivity));
            updatePreview();
        });
    }

    /** Enables the controls of the selected cropping mode only; the other modes keep their values. */
    private void applyCropMode() {
        smartAutoCrop = smartAutoCropRadio.isSelected();
        smartAutoCropSensitivitySlider.setEnabled(smartAutoCrop);
        sensitivityValueLabel.setEnabled(smartAutoCrop);
        setManualCropEnabled(manualCropRadio.isSelected());
        updatePreview();
    }

    private void setManualCropEnabled(boolean enabled) {
        cropLeftSpinner.setEnabled(enabled);
        cropRightSpinner.setEnabled(enabled);
        cropTopSpinner.setEnabled(enabled);
        cropBottomSpinner.setEnabled(enabled);
        for (JLabel unit : marginUnitLabels) {
            unit.setEnabled(enabled);
        }
    }
    
    /**
     * Updates the enabled state of skip spinners and their labels
     * 
     * @param enabled Whether the components should be enabled
     */
    private void updateSkipComponentsEnabled(boolean enabled) {
        skipStartSpinner.setEnabled(enabled);
        skipEndSpinner.setEnabled(enabled);
        
        // Update the labels in the spinner panels
        Container parent = skipImagesCheckbox.getParent();
        if (parent instanceof JPanel) {
            // Find the spinner panels and update their labels
            for (Component comp : parent.getComponents()) {
                if (comp instanceof JPanel spinnerPanel) {
                    // This is one of our spinner panels
                    for (Component spinnerComponent : spinnerPanel.getComponents()) {
                        if (spinnerComponent instanceof JLabel) {
                            spinnerComponent.setEnabled(enabled);
                        }
                    }
                }
            }
        }
    }

    /**
     * Rebuilds the input files list from the content of the root folder: one checkbox
     * per folder or archive the engine can process, other files greyed out. Names the
     * user unchecked stay unchecked; anything new starts checked.
     */
    private void updateInputFilesPane() {
        inputListPanel.removeAll();
        inputCheckboxes.clear();
        inputListingFailed = false;
        inputListPanel.setBackground(UIManager.getColor("List.background"));
        inputListPanel.getParent().setBackground(UIManager.getColor("List.background"));

        if (rootFolder.isEmpty()) {
            addInputInfoRow("No folder selected", 0, Font.ITALIC, null);
        } else if (!new File(rootFolder).isDirectory()) {
            inputListingFailed = true;
            addInputInfoRow("Folder not found or not readable", 0, Font.PLAIN, Color.decode(getErrorColor()));
        } else {
            try {
                File folder = new File(rootFolder);
                File[] files = folder.listFiles();
                Set<String> processable = new HashSet<>();
                for (Path input : BatchProcessor.discoverInputs(folder.toPath())) {
                    processable.add(input.getFileName().toString());
                }

                if (files == null || files.length == 0) {
                    addInputInfoRow("Folder is empty", 0, Font.ITALIC, null);
                } else {
                    // Folders first, then archives, then everything else
                    java.util.Arrays.sort(files, (f1, f2) -> {
                        int rank1 = f1.isDirectory() ? 0 : isArchiveFile(f1.getPath()) ? 1 : 2;
                        int rank2 = f2.isDirectory() ? 0 : isArchiveFile(f2.getPath()) ? 1 : 2;
                        if (rank1 != rank2) return Integer.compare(rank1, rank2);
                        return f1.getName().compareToIgnoreCase(f2.getName());
                    });
                    for (File file : files) {
                        if (processable.contains(file.getName())) {
                            addInputCheckbox(file);
                            if (flattenDirectories && file.isDirectory()) {
                                // Flatten mode: show which nested folders become volumes
                                appendDirectoryTree(file, 1);
                            }
                        } else {
                            addInputInfoRow((file.isDirectory() ? "📁 " : "📄 ") + file.getName(),
                                0, Font.PLAIN, Color.decode(getIgnoredColor()));
                        }
                    }
                }
                // Only a successful listing may forget names: a failed one must not re-check anything
                uncheckedInputs.retainAll(inputCheckboxes.keySet());
            } catch (IOException | RuntimeException e) {
                inputListingFailed = true;
                addInputInfoRow("Error reading folder: " + e.getMessage(), 0, Font.PLAIN,
                    Color.decode(getErrorColor()));
            }
        }

        updateSelectionControls();
        inputListPanel.revalidate();
        inputListPanel.repaint();
    }

    private void addInputCheckbox(File file) {
        String name = file.getName();
        JCheckBox box = new JCheckBox((file.isDirectory() ? "📁 " : "📦 ") + name
            + (file.isDirectory() ? "" : " (Archive)"), !uncheckedInputs.contains(name));
        // File names are shown literally, never interpreted as HTML.
        box.putClientProperty("html.disable", Boolean.TRUE);
        box.setOpaque(false);
        box.setFont(box.getFont().deriveFont(Font.BOLD));
        box.setAlignmentX(LEFT_ALIGNMENT);
        box.setEnabled(!inputsLocked);
        styleInputCheckbox(box);
        box.addActionListener(e -> {
            if (box.isSelected()) {
                uncheckedInputs.remove(name);
            } else {
                uncheckedInputs.add(name);
            }
            styleInputCheckbox(box);
            updateSelectionControls();
            updatePreview();
        });
        inputCheckboxes.put(name, box);
        inputListPanel.add(box);
    }

    private void styleInputCheckbox(JCheckBox box) {
        box.setForeground(Color.decode(box.isSelected() ? getProcessableColor() : getIgnoredColor()));
    }

    /** Adds a non-selectable line to the input list. A null colour keeps the default text colour. */
    private void addInputInfoRow(String text, int indent, int fontStyle, Color colour) {
        JLabel label = new JLabel(text);
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setFont(label.getFont().deriveFont(fontStyle));
        if (colour != null) {
            label.setForeground(colour);
        }
        // Lines up with the text of the checkboxes above
        label.setBorder(new EmptyBorder(2, 4 + indent * 20, 2, 0));
        label.setAlignmentX(LEFT_ALIGNMENT);
        inputListPanel.add(label);
    }

    private void setAllInputsSelected(boolean selected) {
        for (Map.Entry<String, JCheckBox> entry : inputCheckboxes.entrySet()) {
            entry.getValue().setSelected(selected);
            styleInputCheckbox(entry.getValue());
            if (selected) {
                uncheckedInputs.remove(entry.getKey());
            } else {
                uncheckedInputs.add(entry.getKey());
            }
        }
        updateSelectionControls();
        updatePreview();
    }

    /** Names of the checked folders and archives, in display order. */
    private java.util.List<String> selectedInputNames() {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (Map.Entry<String, JCheckBox> entry : inputCheckboxes.entrySet()) {
            if (entry.getValue().isSelected()) {
                names.add(entry.getKey());
            }
        }
        return names;
    }

    private void updateSelectionControls() {
        boolean usable = !inputCheckboxes.isEmpty() && !inputsLocked;
        selectAllButton.setEnabled(usable);
        selectNoneButton.setEnabled(usable);
        refreshInputsButton.setEnabled(!rootFolder.isEmpty() && !inputsLocked);
        selectionCountLabel.setText(inputCheckboxes.isEmpty() ? " "
            : selectedInputNames().size() + " of " + inputCheckboxes.size() + " selected");
    }

    /** Switches to another source folder; the previous folder's unchecked names do not carry over. */
    private void setRootFolder(String path) {
        if (!path.equals(rootFolder)) {
            uncheckedInputs.clear();
        }
        rootFolder = path;
    }

    /**
     * Makes the folder written in the Location field the current one.
     *
     * @param flagInvalid show the text as an error when it is not a folder; false while
     *        the text may still be incomplete
     */
    private void applyFolderFieldPath(boolean flagInvalid) {
        // The folder of a running batch is not swapped under it (the field is read-only
        // during a run; this covers anything that still reaches here).
        if (inputsLocked) return;
        String text = rootFolderField.getText();
        if (text.isBlank()) return;
        File dir = LocationText.folder(text);
        if (dir == null) {
            if (flagInvalid) {
                rootFolderField.setForeground(UIManager.getColor("TextField.errorForeground") != null
                    ? UIManager.getColor("TextField.errorForeground") : Color.RED);
            }
            return;
        }
        String path = dir.getAbsolutePath();
        if (!path.equals(rootFolder)) {
            setRootFolder(path);
            // New source folder: drop the stale run log so updatePreview() can
            // show the settings preview for the freshly selected input again.
            logShowsProcessingResults = false;
            updateInputFilesPane();
            updatePreview();
        }
        rootFolderField.setForeground(UIManager.getColor("TextField.foreground"));
        // The text is tidied (quotes, spaces, relative path) only once the user is done
        // with it: rewriting it under a caret that may still be typing would lose input.
        if (flagInvalid && !text.equals(rootFolder)) {
            rootFolderField.setText(rootFolder);
        }
    }

    private static String sanitizeForFilename(String input) {
        if (input == null) return "";
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        if (isWindows) {
            return input.replaceAll("[\\\\/:*?\"<>|\\u0000-\\u001F]", "");
        } else {
            return input.replaceAll("[/\\u0000]", "");
        }
    }

    private boolean isArchiveFile(String filePath) {
        String lowerPath = filePath.toLowerCase();
        return lowerPath.endsWith(".zip") || lowerPath.endsWith(".cbz") ||
               lowerPath.endsWith(".rar") || lowerPath.endsWith(".cbr");
    }

    private boolean isImageFile(String filePath) {
        String lower = filePath.toLowerCase();
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
               lower.endsWith(".gif") || lower.endsWith(".bmp") || lower.endsWith(".webp");
    }

    private boolean hasDirectImages(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f.isFile() && isImageFile(f.getName())) return true;
        }
        return false;
    }

    private boolean hasAnyImages(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f.isFile() && isImageFile(f.getName())) return true;
            if (f.isDirectory() && hasAnyImages(f)) return true;
        }
        return false;
    }

    /** Lists the sub-folders of {@code dir}: bold when they hold images directly, greyed when they hold none. */
    private void appendDirectoryTree(File dir, int depth) {
        File[] children = dir.listFiles(File::isDirectory);
        if (children == null || children.length == 0) return;
        java.util.Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

        for (File child : children) {
            if (hasDirectImages(child)) {
                addInputInfoRow("📁 " + child.getName(), depth, Font.BOLD, null);
            } else if (hasAnyImages(child)) {
                addInputInfoRow("📁 " + child.getName(), depth, Font.PLAIN, null);
            } else {
                addInputInfoRow("📁 " + child.getName(), depth, Font.PLAIN, Color.decode(getIgnoredColor()));
            }
            appendDirectoryTree(child, depth + 1);
        }
    }

    private void updatePreview() {
        StringBuilder text = new StringBuilder();
        text.append("=== PROCESSING PREVIEW ===\n\n");
        
        // Root folder info
        if (rootFolder.isEmpty()) {
            text.append("Folder: No folder selected\n");
        } else {
            text.append("Folder: " + rootFolder + "\n");
        }
        
        if (!inputCheckboxes.isEmpty()) {
            text.append("Selected inputs: ").append(selectedInputNames().size())
                .append(" of ").append(inputCheckboxes.size()).append("\n");
        }

        // Flatten mode
        if (flattenDirectories) {
            text.append("Directory mode: Flatten — one output file per nested manga folder\n");
        }

        // Custom title
        if (useCustomTitle) {
            String t = customTitleField.getText().trim();
            text.append("Output title: ").append(t.isEmpty() ? "(none entered)" : "\"" + t + " <number>\"").append("\n");
        }

        // Splitting mode
        text.append("Splitting: ");
        switch (splitMode) {
            case WIDE_ONLY -> text.append("Auto-detect double pages\n");
            case NEVER -> text.append("Keep all images original\n");
            case ALL -> text.append("Split all images in half\n");
        }
        
        // Reading direction (if applicable)
        if (splitMode.splits()) {
            text.append("Reading direction: ");
            text.append(isJapaneseManga ? 
                "Japanese style (right to left)" : 
                "Western style (left to right)");
            text.append("\n");
        }
        
        // Exception images
        if (splitMode.splits() && skipImagesCheckbox.isSelected()) {
            text.append("Page exceptions: Skip splitting the first ").append(skipImagesFromStart);
            text.append(" and the last ").append(skipImagesFromEnd);
            text.append(" images of each manga\n");
        }
        
        // Rotation info
        if (rotateWideImages && (splitMode != SplitMode.ALL || skipImagesCheckbox.isSelected())) {
            text.append("Image rotation: Wide images will be rotated 90° clockwise\n");
        }
        
        // Crop information (one mode at a time)
        if (smartAutoCrop) {
            text.append("Cropping: smart autocrop (sensitivity ").append(smartAutoCropSensitivity).append(")\n");
        } else if (manualCropRadio.isSelected()) {
            if (cropLeft > 0 || cropRight > 0 || cropTop > 0 || cropBottom > 0) {
                text.append("Cropping: manual, Left=" + cropLeft + "px, Right=" + cropRight
                    + "px, Top=" + cropTop + "px, Bottom=" + cropBottom + "px\n");
            } else {
                text.append("Cropping: manual, all margins 0 (no effect)\n");
            }
        } else {
            text.append("Cropping: none\n");
        }
        
        // Output format
        text.append("Output format: ");
        text.append(outputFormat.label()).append("\n");
        
        // File handling
        text.append("Input Files handling: ");
        if (deleteOriginals) {
            text.append("Original files will be DELETED after processing");
        } else {
            text.append("Original files will be kept");
        }
        text.append("\n\n");
        
        // What will happen
        text.append("THE PROGRAM WILL:\n");
        boolean partialSelection = selectedInputNames().size() < inputCheckboxes.size();
        if (partialSelection) {
            text.append("- Process only the folders and archives checked in Input Files\n");
        }
        text.append(partialSelection
            ? "- Extract the selected archive files (CBZ, CBR, ZIP, RAR)\n"
            : "- Extract all archive files (CBZ, CBR, ZIP, RAR)\n");
        if (flattenDirectories) {
            text.append("- Create one output file per nested manga sub-folder\n");
        }
        
        // Add cropping step if needed (one mode at a time)
        if (smartAutoCrop) {
            text.append("- Smart-autocrop uniform outer margins on each image; ")
                .append("for double-page spreads, split on the detected spine\n");
        } else if (manualCropRadio.isSelected()
                && (cropLeft > 0 || cropRight > 0 || cropTop > 0 || cropBottom > 0)) {
            text.append("- Crop " + cropLeft + "px from left, " + cropRight + "px from right, " +
                       cropTop + "px from top, " + cropBottom + "px from bottom of each image\n");
        }
        
        if (splitMode == SplitMode.WIDE_ONLY) {
            text.append("- Analyze each image and split those that are wider than tall\n");
        } else if (splitMode == SplitMode.ALL) {
            text.append("- Split all images in half\n");
        }
        
        if (splitMode.splits() && skipImagesCheckbox.isSelected() && 
            (skipImagesFromStart > 0 || skipImagesFromEnd > 0)) {
            text.append("- Skip splitting images at the beginning and end as specified\n");
        }
        
        if (rotateWideImages && (splitMode != SplitMode.ALL || skipImagesCheckbox.isSelected())) {
            text.append("- Rotate wide images (width > height) 90° clockwise\n");
        }
        
        if (resizeCheckbox.isSelected()) {
            text.append("- Shrink pages taller than ").append(resizeHeight)
                .append(" px to that height, keeping their proportions\n");
        }
        if (convertPngCheckbox.isSelected()) {
            text.append("- Convert PNG pages to JPEG\n");
        }
        // The quality applies to every JPEG page a step rewrites, not only to resized ones.
        boolean rewritesPages = smartAutoCrop
            || (manualCropRadio.isSelected() && (cropLeft > 0 || cropRight > 0 || cropTop > 0 || cropBottom > 0))
            || splitMode.splits() || rotateWideImages
            || resizeCheckbox.isSelected() || convertPngCheckbox.isSelected();
        if (rewritesPages) {
            text.append("- Write rewritten JPEG pages at ").append(jpegQualitySpinner.getValue()).append("% quality\n");
        }

        text.append("- Create new ").append(outputFormat.plural()).append(" for each manga\n");
        
        if (deleteOriginals) {
            text.append(partialSelection
                ? "- Delete the selected original archive files and folders\n"
                : "- Delete original archive files and extracted folders\n");
        }
        
        // Only replace the log pane with the settings preview if we're not currently
        // showing (or holding) processing output. This keeps the run log visible after
        // a batch finishes until the user chooses a different source folder.
        if (!logShowsProcessingResults) {
            logArea.setText(text.toString());
        }
    }
    
    private void startProcessing() {
        // Get current configuration
        if (skipImagesCheckbox.isSelected()) {
            skipImagesFromStart = (Integer) skipStartSpinner.getValue();
            skipImagesFromEnd = (Integer) skipEndSpinner.getValue();
        } else {
            skipImagesFromStart = 0;
            skipImagesFromEnd = 0;
        }
        rotateWideImages = rotateWideImagesCheckbox.isSelected();
        
        // Get crop values (already set by event handlers but to be safe)
        cropLeft = (Integer) cropLeftSpinner.getValue();
        cropRight = (Integer) cropRightSpinner.getValue();
        cropTop = (Integer) cropTopSpinner.getValue();
        cropBottom = (Integer) cropBottomSpinner.getValue();
        smartAutoCrop = smartAutoCropRadio.isSelected();
        smartAutoCropSensitivity = smartAutoCropSensitivitySlider.getValue();

        // Manual margins only apply in the "Manual margins" mode; the spinners keep
        // their values in the other modes so the user can switch back.
        boolean manualCrop = manualCropRadio.isSelected();
        int effectiveCropLeft   = manualCrop ? cropLeft : 0;
        int effectiveCropRight  = manualCrop ? cropRight : 0;
        int effectiveCropTop    = manualCrop ? cropTop : 0;
        int effectiveCropBottom = manualCrop ? cropBottom : 0;
        
        // A height still being typed is committed (or reverted) before it is used.
        int effectiveResizeHeight = resizeCheckbox.isSelected() ? readResizeHeight() : 0;

        // Only what is checked right now is processed; the engine ignores anything else,
        // including files that appeared in the folder after the list was built.
        java.util.List<String> selectedInputs = selectedInputNames();

        // Update UI for processing state
        setProcessingState(true);
        clearLog();
        // From now on, the log pane holds the processing output; updatePreview() will
        // leave it alone until the user picks a new source folder.
        logShowsProcessingResults = true;
        appendToLog("Starting manga processing...");
        appendToLog("Root folder: " + rootFolder);
        
        lastResult = null;
        overwriteAnswerForRun = null;
        overwritesAccepted.clear();
        // Freeze the configuration: the worker only ever sees this validated snapshot.
        BatchOptions options = BatchOptions.builder()
            .rootFolder(rootFolder)
            .splitMode(splitMode)
            .japaneseManga(isJapaneseManga)
            .deleteOriginals(deleteOriginals)
            .skipImagesFromStart(skipImagesFromStart)
            .skipImagesFromEnd(skipImagesFromEnd)
            .rotateWideImages(rotateWideImages)
            .outputFormat(outputFormat)
            .crop(effectiveCropLeft, effectiveCropRight, effectiveCropTop, effectiveCropBottom)
            .smartAutoCrop(smartAutoCrop)
            .smartAutoCropSensitivity(smartAutoCropSensitivity)
            .flattenDirectories(flattenDirectories)
            .useCustomTitle(useCustomTitle)
            .customTitle(customTitleField.getText())
            .selectedInputs(selectedInputs)
            .resizeHeight(effectiveResizeHeight)
            .jpegQuality((Integer) jpegQualitySpinner.getValue())
            .convertPngToJpeg(convertPngCheckbox.isSelected())
            .build();

        // Create and start worker thread for background processing
        currentWorker = new SwingWorker<BatchResult, String>() {
            @Override
            protected BatchResult doInBackground() throws Exception {
                try {
                    return runBatch();
                } finally {
                    // Runs when the engine has really returned, unlike done(), which fires as
                    // soon as cancel() is called.
                    SwingUtilities.invokeLater(() -> engineStopped(isCancelled()));
                }
            }

            private BatchResult runBatch() throws Exception {
                publish("Split mode: " + splitMode.label());
                if (splitMode.splits()) {
                    publish("Reading direction: " + (isJapaneseManga ? "Japanese (right to left)" : "Western (left to right)"));
                }

                if (skipImagesCheckbox.isSelected() && (skipImagesFromStart > 0 || skipImagesFromEnd > 0)) {
                    publish("Skipping " + skipImagesFromStart + " images from start and " +
                            skipImagesFromEnd + " images from end of each manga");
                }

                // Add logging for crop values if any
                if (smartAutoCrop) {
                    publish("Cropping: smart autocrop (sensitivity " + smartAutoCropSensitivity + ")");
                } else if (effectiveCropLeft > 0 || effectiveCropRight > 0
                        || effectiveCropTop > 0 || effectiveCropBottom > 0) {
                    publish("Cropping: manual, Left=" + effectiveCropLeft + "px, Right=" + effectiveCropRight +
                           "px, Top=" + effectiveCropTop + "px, Bottom=" + effectiveCropBottom + "px");
                }

                if (rotateWideImages && splitMode != SplitMode.ALL) {
                    publish("Wide images will be rotated 90° clockwise");
                }

                publish("Output format: " + outputFormat.label());
                publish("File handling: " + (deleteOriginals ? "Delete originals" : "Keep originals"));
                publish("------------------------------");

                lastResult = BatchProcessor.run(options, MangaPagesSplitterUI.this);
                return lastResult;
            }

            @Override
            protected void process(java.util.List<String> chunks) {
                for (String message : chunks) {
                    appendToLog(message);
                }
            }

            @Override
            protected void done() {
                if (isCancelled()) {
                    return; // engineStopped() reports once the engine has actually stopped
                }
                try {
                    BatchResult result = get();
                    appendToLog("------------------------------");
                    appendToLog(result.summary());
                    for (String failure : result.failures) {
                        appendToLog("  ERROR: " + failure);
                    }
                    for (String warning : result.warnings) {
                        appendToLog("  warning: " + warning);
                    }
                } catch (CancellationException e) {
                    // handled by engineStopped()
                } catch (InterruptedException e) {
                    appendToLog("Processing was interrupted!");
                } catch (ExecutionException e) {
                    appendToLog("------------------------------");
                    appendToLog("Processing FAILED: " + e.getCause().getMessage());
                    e.getCause().printStackTrace();
                }
            }
        };

        currentWorker.execute();
    }
    
    private void setProcessingState(boolean processing) {
        // Update UI components
        startButton.setEnabled(!processing);
        cancelButton.setEnabled(processing);
        browseButton.setEnabled(!processing);
        // The folder of a running batch cannot be changed, by button or by typing.
        rootFolderField.setEditable(!processing);
        
        // Disable configuration while processing
        autoDetectRadio.setEnabled(!processing);
        keepOriginalRadio.setEnabled(!processing);
        splitAllRadio.setEnabled(!processing);
        
        // Update entire panels based on current mode
        if (!processing) {
            // Only update these panels if we're not in processing state
            if (autoDetectRadio.isSelected()) {
                setDirectionPanelEnabled(true);
                setExceptionsPanelEnabled(true);
                setRotationPanelEnabled(true);
            } else if (keepOriginalRadio.isSelected()) {
                setDirectionPanelEnabled(false);
                setExceptionsPanelEnabled(false);
                setRotationPanelEnabled(true);
            } else if (splitAllRadio.isSelected()) {
                setDirectionPanelEnabled(true);
                setExceptionsPanelEnabled(true);
                // Only enable rotation if we have exceptions
                setRotationPanelEnabled(skipImagesCheckbox.isSelected());
            }
        } else {
            // If processing, disable all panels
            setDirectionPanelEnabled(false);
            setExceptionsPanelEnabled(false);
            setRotationPanelEnabled(false);
        }
        
        // The selection is frozen for the duration of the run
        inputsLocked = processing;
        for (JCheckBox box : inputCheckboxes.values()) {
            box.setEnabled(!processing);
        }
        updateSelectionControls();
        flattenDirectoriesCheckbox.setEnabled(!processing);
        customTitleCheckbox.setEnabled(!processing);
        customTitleField.setEnabled(!processing && useCustomTitle);
        keepFilesRadio.setEnabled(!processing);
        deleteFilesRadio.setEnabled(!processing);
        
        resizeCheckbox.setEnabled(!processing);
        resizeHeightCombo.setEnabled(!processing && resizeCheckbox.isSelected());
        resizeUnitLabel.setEnabled(!processing && resizeCheckbox.isSelected());
        jpegQualitySpinner.setEnabled(!processing);
        convertPngCheckbox.setEnabled(!processing);

        // Cropping controls: radios off while processing, mode controls follow the selected mode
        noCropRadio.setEnabled(!processing);
        smartAutoCropRadio.setEnabled(!processing);
        manualCropRadio.setEnabled(!processing);
        smartAutoCropSensitivitySlider.setEnabled(!processing && smartAutoCrop);
        sensitivityValueLabel.setEnabled(!processing && smartAutoCrop);
        setManualCropEnabled(!processing && manualCropRadio.isSelected());
        
        // Disable format selection while processing
        cbzFormatRadio.setEnabled(!processing);
        cbrFormatRadio.setEnabled(!processing);
        zipFormatRadio.setEnabled(!processing);
        rarFormatRadio.setEnabled(!processing);
        folderFormatRadio.setEnabled(!processing);
        
        // Reset progress bar
        if (processing) {
            progressBar.setValue(0);
            progressBar.setString("Starting...");
        } else {
            progressBar.setValue(0);
            progressBar.setString("Ready");
        }

        // If we're returning from processing, update the panes
        if (!processing && !rootFolder.isEmpty()) {
            updateInputFilesPane();
            updatePreview();
        }
    }
    
    @Override
    public boolean isCancelled() {
        return currentWorker != null && currentWorker.isCancelled();
    }
    
    @Override
    public void progress(String status, int percentage) {
        SwingUtilities.invokeLater(() -> {
            progressBar.setValue(percentage);
            progressBar.setString(status + " (" + percentage + "%)");
        });
    }
    
    @Override
    public void log(String message) {
        // Called from the processing thread: decide on the event-dispatch thread whether
        // the message still belongs to a live run, so a cancelled run cannot log late.
        SwingUtilities.invokeLater(() -> {
            if (currentWorker != null && !currentWorker.isCancelled()) {
                appendToLog(message);
            }
        });
    }
    
    /**
     * Called from the processing thread: shows the Overwrite / Skip dialog on the
     * event-dispatch thread and waits for the answer. Anything but an explicit
     * "Overwrite" (closing the dialog, a cancelled run) means skip. The "all"
     * choices answer the remaining questions of the run without asking again.
     */
    @Override
    public boolean confirmOverwrite(String volume, Path existing) {
        boolean[] overwrite = {false};
        try {
            SwingUtilities.invokeAndWait(() -> {
                if (isCancelled()) {
                    return;
                }
                // Only an item the user saw in the list and unchecked can be offered for
                // overwriting; anything that turned up since is skipped without asking.
                if (!uncheckedInputs.contains(existing.getFileName().toString())) {
                    return;
                }
                if (overwriteAnswerForRun == null) {
                    boolean isFolder = existing.toFile().isDirectory();
                    JLabel message = new JLabel("<html>The output of <b>" + escapeHtml(volume)
                        + "</b> would be named <b>" + escapeHtml(existing.getFileName().toString()) + "</b>,<br>but "
                        + (isFolder ? "a folder" : "a file")
                        + " with that name already exists and is not selected.<br><br>"
                        + "Overwrite permanently deletes the existing " + (isFolder ? "folder" : "file") + ".<br>"
                        + "Skip leaves it untouched and does not process this item.</html>");
                    Object[] choices = {"Overwrite", "Overwrite all", "Skip", "Skip all"};
                    int choice = JOptionPane.showOptionDialog(this, message, "Name already in use",
                        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[2]);
                    overwrite[0] = choice == 0 || choice == 1;
                    if (choice == 1 || choice == 3) {
                        overwriteAnswerForRun = overwrite[0];
                    }
                } else {
                    overwrite[0] = overwriteAnswerForRun;
                }
                if (overwrite[0]) {
                    overwritesAccepted.add(existing.getFileName().toString());
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.lang.reflect.InvocationTargetException e) {
            e.getCause().printStackTrace();
        }
        return overwrite[0];
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void appendToLog(String message) {
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss");
        String timestamp = sdf.format(new Date());
        logArea.append("[" + timestamp + "] " + message + "\n");
        
        // Scroll to the bottom
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }
    
    private void clearLog() {
        logArea.setText("");
    }
    
    /**
     * Enables or disables the entire reading direction panel including its title
     * 
     * @param enabled Whether the panel should be enabled
     */
    private void setDirectionPanelEnabled(boolean enabled) {
        // Enable/disable the radio buttons
        japaneseRadio.setEnabled(enabled);
        westernRadio.setEnabled(enabled);
        
        // Get the parent panel and update its title color
        Container parent = japaneseRadio.getParent();
        if (parent instanceof JPanel panel) {
            TitledBorder border = (TitledBorder) panel.getBorder();
            border.setTitleColor(enabled ? UIManager.getColor("Label.foreground") : UIManager.getColor("Label.disabledForeground"));
            panel.repaint(); // Force a repaint to show the color change
        }
    }

    /**
     * Enables or disables the entire exceptions panel including its title
     * and all child components
     * 
     * @param enabled Whether the panel should be enabled
     */
    private void setExceptionsPanelEnabled(boolean enabled) {
        // Enable/disable the checkbox
        skipImagesCheckbox.setEnabled(enabled);
        
        // If panel is disabled, disable all children
        if (!enabled) {
            // Get all components in the spinner panels and set their enabled state to false
            Container parent = skipImagesCheckbox.getParent();
            if (parent instanceof JPanel panel) {
                
                // Set the enabled state for all child components
                for (Component comp : panel.getComponents()) {
                    if (comp instanceof JPanel spinnerPanel) {
                        // This is one of our spinner panels
                        for (Component spinnerComponent : spinnerPanel.getComponents()) {
                            spinnerComponent.setEnabled(false);
                        }
                    }
                }
                
                // Always set spinners enabled state directly to ensure it's correct
                skipStartSpinner.setEnabled(false);
                skipEndSpinner.setEnabled(false);
                
                // Update border color
                TitledBorder border = (TitledBorder) panel.getBorder();
                border.setTitleColor(UIManager.getColor("Label.disabledForeground"));
                panel.repaint(); // Force a repaint to show the color change
            }
        } else {
            // If panel is enabled, enable checkbox and set spinner state based on checkbox
            boolean spinnerEnabled = skipImagesCheckbox.isSelected();
            updateSkipComponentsEnabled(spinnerEnabled);
            
            // Update border color
            Container parent = skipImagesCheckbox.getParent();
            if (parent instanceof JPanel panel) {
                TitledBorder border = (TitledBorder) panel.getBorder();
                border.setTitleColor(UIManager.getColor("Label.foreground"));
                panel.repaint();
            }
        }
    }

    /**
     * Enables or disables the entire rotation panel including its title
     * 
     * @param enabled Whether the panel should be enabled
     */
    private void setRotationPanelEnabled(boolean enabled) {
        // Enable/disable the checkbox
        rotateWideImagesCheckbox.setEnabled(enabled);
        
        // Get the parent panel and update its title color
        Container parent = rotateWideImagesCheckbox.getParent();
        if (parent instanceof JPanel panel) {
            TitledBorder border = (TitledBorder) panel.getBorder();
            border.setTitleColor(enabled ? UIManager.getColor("Label.foreground") : UIManager.getColor("Label.disabledForeground"));
            panel.repaint(); // Force a repaint to show the color change
        }
    }
    
    private void resetUIAfterProcessing() {
        setProcessingState(false);
    }

    /** Called on the EDT once the engine thread has returned, whether it finished or was cancelled. */
    private void engineStopped(boolean cancelled) {
        if (cancelled) {
            appendToLog("------------------------------");
            appendToLog(lastResult != null ? lastResult.summary()
                    : "Processing cancelled. No input files were deleted.");
        }
        // An unchecked item that really was replaced is now a fresh output, listed checked
        // like the others. One that was not (cancel, failure) stays unchecked.
        if (lastResult != null) {
            for (Path output : lastResult.outputs) {
                // Ignoring case: the replaced item may have been listed under another spelling
                String name = output.getFileName().toString();
                overwritesAccepted.stream().filter(name::equalsIgnoreCase).forEach(uncheckedInputs::remove);
            }
        }
        overwritesAccepted.clear();
        resetUIAfterProcessing();
    }

    /** True while a batch is running (or still stopping after a cancel request). */
    private boolean isProcessing() {
        return startButton != null && !startButton.isEnabled() && currentWorker != null;
    }
    
}
