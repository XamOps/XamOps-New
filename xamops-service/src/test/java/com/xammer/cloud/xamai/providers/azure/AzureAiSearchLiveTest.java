package com.xammer.cloud.xamai.providers.azure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.GroundingPassage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Searches the real playbook index. Skipped unless XAMAI_LIVE_SEARCH_ENDPOINT is set; signs in with az login.
 *
 * <pre>XAMAI_LIVE_SEARCH_ENDPOINT=https://xamai-search-2500448.search.windows.net \
 *   mvn -f xamops-service/pom.xml test -Dtest=AzureAiSearchLiveTest</pre>
 */
@EnabledIfEnvironmentVariable(named = "XAMAI_LIVE_SEARCH_ENDPOINT", matches = "https://.+")
class AzureAiSearchLiveTest {

    private final AzureAiSearchGroundingProvider search = new AzureAiSearchGroundingProvider(new ObjectMapper(),
            System.getenv("XAMAI_LIVE_SEARCH_ENDPOINT"), "xamai-playbooks", "",
            AzureEntraAuth.credentialFor(null, null, null));

    @Test
    void findsTheStoragePlaybookForAStorageQuestion() {
        List<GroundingPassage> found = search.search("what should we do about a storage spend spike", 3);
        assertFalse(found.isEmpty());
        assertEquals("Storage spend spike (Azure Storage, Amazon S3, managed disks)", found.get(0).title());
    }

    @Test
    void findsTheWastePlaybookForUnattachedDisks() {
        List<GroundingPassage> found = search.search("unattached disks", 3);
        assertEquals("Idle and unattached resources", found.get(0).title());
    }
}
