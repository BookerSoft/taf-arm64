package com.faforever.client.player;

import com.faforever.client.game.Game;
import com.faforever.client.game.PlayerStatus;
import com.faforever.client.remote.domain.GameStatus;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The server says what a player is doing; the game they are in does not change it. */
public class PlayerTest {
  private Player instance;

  @Before
  public void setUp() {
    instance = new Player("junit");
  }

  @Test
  public void testStatusFollowsServer() {
    for (com.faforever.client.remote.domain.PlayerStatus state : com.faforever.client.remote.domain.PlayerStatus.values()) {
      instance.updateFromDto(dto(state));
      assertEquals(state.name(), instance.getStatus().name());
    }
  }

  @Test
  public void testGameDoesNotChangeStatus() {
    assertEquals(PlayerStatus.IDLE, instance.getStatus());
    instance.updateFromDto(dto(com.faforever.client.remote.domain.PlayerStatus.HOSTING));

    Game game = new Game();
    game.setStatus(GameStatus.LIVE);
    instance.setGame(game);
    assertEquals(PlayerStatus.HOSTING, instance.getStatus());

    instance.setGame(null);
    assertEquals(PlayerStatus.HOSTING, instance.getStatus());
  }

  private static com.faforever.client.remote.domain.Player dto(com.faforever.client.remote.domain.PlayerStatus state) {
    com.faforever.client.remote.domain.Player dto = new com.faforever.client.remote.domain.Player();
    dto.setLogin("junit");
    dto.setState(state);
    dto.setCurrentGameUid(0);
    dto.setNumberOfGames(0);
    return dto;
  }
}
