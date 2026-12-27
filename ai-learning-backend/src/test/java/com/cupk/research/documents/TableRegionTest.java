package com.cupk.research.documents;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class TableRegionTest {
    @Test void cellExtractionUsesTableBodyCoordinatesRatherThanCaptionEnvelope() throws Exception {
        var result = new GrobidAdapter("").parseTei("<TEI><text><body><figure type='table' coords='1,0,0,100,100'><head>Table 1</head><table coords='1,10,20,80,60'/></figure></body></text></TEI>");
        var elements = (List<Map<String,Object>>) result.get("elements");
        assertEquals("1,10,20,80,60", elements.getFirst().get("coords"));
    }
}
