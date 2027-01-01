package com.faforever.client.preferences;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.fx.JavaFxUtil;
import com.faforever.client.test.AbstractPlainJavaFxTest;
import com.faforever.client.update.ClientConfiguration;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Without a connection the client shows a dialog and ends; it must not freeze before the dialog appears. */
public class PreferencesServiceOfflineTest extends AbstractPlainJavaFxTest {

  // static: the service fetches the configuration from its constructor
  private static CountDownLatch dialogShown;
  private static CountDownLatch exited;

  private PreferencesService instance;

  @Before
  public void setUp() {
    dialogShown = new CountDownLatch(1);
    exited = new CountDownLatch(1);
  }

  private void startOffline(CountDownLatch userClosesDialog) {
    instance = new PreferencesService(new ClientProperties()) { // no address, so fetching fails at once
      @Override
      void showNoConnectionDialog(IOException e) {
        dialogShown.countDown();
        try {
          userClosesDialog.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
          Thread.currentThread().interrupt();
        }
      }

      @Override
      void exitClient() {
        exited.countDown();
      }
    };
  }

  @Test
  public void fxThreadDoesNotWaitForTheDialogItHasToShow() throws Exception {
    CompletableFuture<ClientConfiguration> result = new CompletableFuture<>();
    CountDownLatch fxThreadBusy = new CountDownLatch(1);
    JavaFxUtil.runLater(() -> {
      try {
        fxThreadBusy.await(20, TimeUnit.SECONDS);
        result.complete(instance.getClientRemoteConfiguration());
      } catch (Exception e) {
        result.completeExceptionally(e);
      }
    });
    startOffline(new CountDownLatch(0));
    fxThreadBusy.countDown();

    assertNull(result.get(10, TimeUnit.SECONDS));
    assertTrue(dialogShown.await(10, TimeUnit.SECONDS));
    assertTrue(exited.await(10, TimeUnit.SECONDS));
  }

  @Test
  public void otherThreadsWaitUntilTheDialogIsClosed() throws Exception {
    CountDownLatch userClosesDialog = new CountDownLatch(1);
    startOffline(userClosesDialog);
    CompletableFuture<ClientConfiguration> result = CompletableFuture.supplyAsync(instance::getClientRemoteConfiguration);

    assertTrue(dialogShown.await(10, TimeUnit.SECONDS));
    Thread.sleep(300);
    assertFalse(result.isDone());

    userClosesDialog.countDown();
    assertNull(result.get(10, TimeUnit.SECONDS));
    assertTrue(exited.await(10, TimeUnit.SECONDS));
  }
}
