package com.laiye.adp;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public final class AdpLiveSmokeTest {
    @Test
    void listApplicationsFromAdp() {
        assumeTrue(Boolean.getBoolean("adp.live"), "Enable with -Dadp.live=true");
        var result = new AdpClient().applications().list(Map.of("limit", 1));
        var list = result.path("data").path("list");
        assertTrue(list.isArray(), "Application list is missing");
        System.out.println("ADP live application list succeeded. Items in this page: " + list.size());
    }
}
