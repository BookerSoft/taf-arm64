package ch.micheljung.fxwindow;

import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.layout.AnchorPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;

/**
 * Not intended to be used by the library user.
 */
public class WindowController implements FxStage {

  private static final PseudoClass MAXIMIZED_PSEUDO_CLASS = PseudoClass.getPseudoClass("maximized");

  public Region controlBox;
  public Pane windowRoot;
  public Button minimizeButton;
  public Button maximizeButton;
  public Button restoreButton;
  public Button closeButton;
  public AnchorPane windowContent;

  private final ObservableList<Node> nonCaptionNodes = FXCollections.observableArrayList();

  // Those are not part of the FX window, but set by the user
  private Region titleBar;
  private Node icon;

  public void initialize() {
    minimizeButton.managedProperty().bind(minimizeButton.visibleProperty());
    maximizeButton.managedProperty().bind(maximizeButton.visibleProperty());
    restoreButton.managedProperty().bind(restoreButton.visibleProperty());
    closeButton.managedProperty().bind(closeButton.visibleProperty());

    restoreButton.visibleProperty().bind(maximizeButton.visibleProperty().not());

    windowRoot.sceneProperty().addListener(sceneProperty ->
      windowRoot.getScene().windowProperty().addListener(windowProperty -> {
        maximizeButton.visibleProperty().bind(Bindings.not(windowMaximizedProperty()));
        windowMaximizedProperty().addListener(maximizedProperty -> getStage().getScene().getRoot().pseudoClassStateChanged(MAXIMIZED_PSEUDO_CLASS, isWindowMaximized()));
        getStage().iconifiedProperty().addListener((observable, oldValue, newValue) -> {
          if (!newValue) {
            // Workaround for minimize button not losing its "pressed" status
            maximizeButton.arm();
            maximizeButton.disarm();
          }
        });
      }));
  }

  public void onMinimizeButtonClicked() {
    getStage().setIconified(true);
  }

  public void onMaximiseButtonClicked() {
    setWindowMaximized(true);
  }

  public void onRestoreButtonClicked() {
    setWindowMaximized(false);
  }

  static final boolean MAC = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("mac");

  // macOS maximise, as on Windows/Linux: fill the screen's usable area (below the menu bar, above the Dock) and
  // remember the bounds to restore. JavaFX's setMaximized is not used there: on an undecorated stage it triggers the
  // native zoom, which does not fit the visual bounds reliably.
  private final javafx.beans.property.BooleanProperty macMaximized = new javafx.beans.property.SimpleBooleanProperty();
  private double[] restoreBounds;

  @Override
  public boolean isWindowMaximized() {
    return MAC ? macMaximized.get() : getStage().isMaximized();
  }

  @Override
  public javafx.beans.value.ObservableBooleanValue windowMaximizedProperty() {
    return MAC ? macMaximized : getStage().maximizedProperty();
  }

  @Override
  public void setWindowMaximized(boolean maximized) {
    if (!MAC) {
      getStage().setMaximized(maximized);
      return;
    }
    Stage stage = getStage();
    if (maximized == macMaximized.get()) {
      return;
    }
    if (maximized) {
      restoreBounds = new double[]{stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight()};
      javafx.geometry.Rectangle2D visual = screenOf(stage).getVisualBounds();
      // flag first, so listeners that remember the restored size ignore the maximised bounds
      macMaximized.set(true);
      setBounds(stage, visual.getMinX(), visual.getMinY(), visual.getWidth(), visual.getHeight());
    } else {
      macMaximized.set(false);
      javafx.geometry.Rectangle2D visual = screenOf(stage).getVisualBounds();
      double[] b = restoreBounds != null ? restoreBounds
          : new double[]{visual.getMinX() + visual.getWidth() * 0.1, visual.getMinY() + visual.getHeight() * 0.1,
              visual.getWidth() * 0.8, visual.getHeight() * 0.8};
      double w = Math.min(b[2], visual.getWidth());
      double h = Math.min(b[3], visual.getHeight());
      double x = Math.max(visual.getMinX(), Math.min(b[0], visual.getMaxX() - w));
      double y = Math.max(visual.getMinY(), Math.min(b[1], visual.getMaxY() - h));
      setBounds(stage, x, y, w, h);
    }
  }

  /**
   * Dragging the title bar of a maximised window (macOS): restore the saved size under the cursor, keeping the
   * cursor at the same relative position across the title bar, like Windows. Returns the new grab offset (x).
   */
  double restoreForDrag(double sceneX) {
    Stage stage = getStage();
    double oldWidth = stage.getWidth();
    double newWidth = restoreBounds != null ? restoreBounds[2] : oldWidth * 0.8;
    double newHeight = restoreBounds != null ? restoreBounds[3] : stage.getHeight() * 0.8;
    macMaximized.set(false);
    stage.setWidth(newWidth);
    stage.setHeight(newHeight);
    return oldWidth > 0 ? newWidth * (sceneX / oldWidth) : sceneX;
  }

  private static void setBounds(Stage stage, double x, double y, double w, double h) {
    stage.setX(x);
    stage.setY(y);
    stage.setWidth(w);
    stage.setHeight(h);
  }

  private static javafx.stage.Screen screenOf(Stage stage) {
    ObservableList<javafx.stage.Screen> screens = javafx.stage.Screen.getScreensForRectangle(
        stage.getX() + stage.getWidth() / 2, stage.getY() + stage.getHeight() / 2, 1, 1);
    return screens.isEmpty() ? javafx.stage.Screen.getPrimary() : screens.get(0);
  }

  public void onCloseButtonClicked() {
    Window window = getStage();
    window.fireEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSE_REQUEST));
  }

  public Stage getStage() {
    return (Stage) windowRoot.getScene().getWindow();
  }

  int getResizeBorderThickness() {
    return 8;
  }

  @Override
  public FxStage setContent(Region node) {
    return setContent(node, getStage());
  }

  FxStage setContent(Region node, Stage stage) {
    windowContent.getChildren().setAll(node);

    stage.minWidthProperty().bind(Bindings.createDoubleBinding(() -> Math.max(node.getMinWidth(), 10), node.minWidthProperty()));
    stage.minHeightProperty().bind(Bindings.createDoubleBinding(() -> Math.max(node.getMinHeight(), 10), node.minHeightProperty()));

    AnchorPane.setBottomAnchor(node, 0d);
    AnchorPane.setLeftAnchor(node, 0d);
    AnchorPane.setRightAnchor(node, 0d);
    AnchorPane.setTopAnchor(node, 0d);
    return this;
  }


  @Override
  public ObservableList<Node> getNonCaptionNodes() {
    return nonCaptionNodes;
  }

  @Override
  public Region getTitleBar() {
    return titleBar;
  }

  @Override
  public FxStage setTitleBar(Region titleBar) {
    this.titleBar = titleBar;
    return this;
  }

  @Override
  public Node getIcon() {
    return icon;
  }

  @Override
  public FxStage setIcon(Node icon) {
    this.icon = icon;
    return this;
  }

  public void setAllowMinimize(boolean allowMinimize) {
    minimizeButton.setDisable(!allowMinimize);
  }
}
