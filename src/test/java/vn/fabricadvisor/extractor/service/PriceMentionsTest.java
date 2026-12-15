package vn.fabricadvisor.extractor.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests for the Vietnamese price reader; needs no model or JSON Schema. */
class PriceMentionsTest {
    private static String show(String query) {
        var text = new StringBuilder();
        for (PriceMentions.Money money : PriceMentions.find(query)) {
            text.append(money.side()).append(' ').append(money.amount().toPlainString()).append(' ')
                    .append(money.currency()).append(' ').append(money.basisOrDefault())
                    .append(money.inclusive() ? " incl" : " excl").append("; ");
        }
        return text.toString().strip();
    }

    private static void expect(String query, String expected) {
        assertEquals(expected, show(query), query);
    }

    @Test
    void upperAndLowerBounds() {
        expect("giá dưới 200 nghìn", "UPPER 200000 VND unspecified excl;");
        expect("giá dưới 1,5 triệu", "UPPER 1500000 VND unspecified excl;");
        expect("giá dưới 1.500.000đ", "UPPER 1500000 VND unspecified excl;");
        expect("300k trở xuống", "UPPER 300000 VND unspecified incl;");
        expect("200k trở lên", "LOWER 200000 VND unspecified incl;");
        expect("từ 200k trở lên", "LOWER 200000 VND unspecified incl;");
        expect("under 200k", "UPPER 200000 VND unspecified excl;");
        expect("at most 300k", "UPPER 300000 VND unspecified incl;");
        expect("nhỏ hơn 500k", "UPPER 500000 VND unspecified excl;");
        expect("trên 100k, dưới 300k", "LOWER 100000 VND unspecified excl; UPPER 300000 VND unspecified excl;");
        expect("giá trên 200000 đồng", "LOWER 200000 VND unspecified excl;");
        expect("dưới 200 nghìn đồng", "UPPER 200000 VND unspecified excl;");
    }

    @Test
    void ranges() {
        expect("từ 100k đến 200k", "LOWER 100000 VND unspecified incl; UPPER 200000 VND unspecified incl;");
        expect("từ 100 đến 200k", "LOWER 100000 VND unspecified incl; UPPER 200000 VND unspecified incl;");
        expect("giá 100-200k", "LOWER 100000 VND unspecified incl; UPPER 200000 VND unspecified incl;");
        expect("100k - 200k", "LOWER 100000 VND unspecified incl; UPPER 200000 VND unspecified incl;");
    }

    @Test
    void shorthandAndSpelledOutAmounts() {
        expect("giá dưới 1tr2", "UPPER 1200000 VND unspecified excl;");
        expect("tối đa 2 triệu rưỡi", "UPPER 2500000 VND unspecified incl;");
        expect("tối đa 2tr5", "UPPER 2500000 VND unspecified incl;");
        expect("dưới 2k5", "UPPER 2500 VND unspecified excl;");
        expect("giá dưới 5 tỷ", "UPPER 5000000000 VND unspecified excl;");
        expect("dưới hai trăm nghìn", "UPPER 200000 VND unspecified excl;");
        expect("tối đa một triệu rưỡi", "UPPER 1500000 VND unspecified incl;");
        expect("tầm ba triệu hai", "TARGET 3200000 VND unspecified incl;");
        expect("không quá hai trăm nghìn năm trăm đồng", "UPPER 200500 VND unspecified incl;");
        expect("không quá hai triệu năm trăm", "UPPER 2500000 VND unspecified incl;");
        expect("dưới hai mươi lăm nghìn", "UPPER 25000 VND unspecified excl;");
        expect("dưới mười lăm nghìn", "UPPER 15000 VND unspecified excl;");
        expect("dưới hai chục nghìn", "UPPER 20000 VND unspecified excl;");
        expect("dưới ba trăm nghìn mỗi mét", "UPPER 300000 VND per_meter excl;");
        expect("dưới hai trăm nghìn đồng", "UPPER 200000 VND unspecified excl;");
    }

    @Test
    void targetsAndUncuedPrices() {
        expect("giá tầm 240k/m", "TARGET 240000 VND per_meter incl;");
        expect("giá 200k", "null 200000 VND unspecified incl;");
    }

    @Test
    void currenciesAndUnits() {
        expect("không quá 270k/m", "UPPER 270000 VND per_meter incl;");
        expect("dưới 20 usd", "UPPER 20 USD unspecified excl;");
        expect("dưới $20", "UPPER 20 USD unspecified excl;");
        expect("giá không quá 270k/m", "UPPER 270000 VND per_meter incl;");
    }

    @Test
    void textThatIsNotAPrice() {
        expect("áo 200 gsm, vải 5 mét", "");
        expect("năm nay tôi cần vải", "");
        expect("tôi cần ba mét vải", "");
    }

    @Test
    void spelledOutNumbersNeedAMoneyUnit() {
        assertEquals(Long.valueOf(200_000L), VietnameseNumberWords.parse(List.of("hai", "trăm", "nghìn")));
        assertEquals(Long.valueOf(1_500_000L), VietnameseNumberWords.parse(List.of("một", "triệu", "rưỡi")));
        assertTrue(VietnameseNumberWords.parse(List.of("năm")) == null);
        assertTrue(VietnameseNumberWords.parse(List.of("ba", "mươi")) == null);
    }

    @Test
    void recognizesPriceTierWordsFromTheResourceFile() {
        for (String text : List.of("Tìm vải đắt tiền", "vải giá hợp lý", "vải Giá Rẻ", "loại cao cấp", "vải hợp túi tiền")) {
            assertTrue(PriceMentions.hasPriceLevel(text), text);
        }
        assertTrue(!PriceMentions.hasPriceLevel("Tìm vải cotton cho mùa hè."));
        assertTrue(!PriceMentions.hasPriceLevel("vải sắp rẻo"), "partial words must not match");
    }

    @Test
    void flagsAbsurdAmountsButKeepsRealisticOnes() {
        assertTrue(PriceMentions.hasOversizedAmount("giá dưới " + "9".repeat(3_000) + " đồng"));
        assertTrue(PriceMentions.hasOversizedAmount("giá dưới 5000 tỷ"));
        assertTrue(!PriceMentions.hasOversizedAmount("giá dưới 5 tỷ"));
        assertTrue(!PriceMentions.hasOversizedAmount("giá dưới 1.000.000.000.000 đồng"));
        assertTrue(!PriceMentions.hasOversizedAmount("Tìm vải cotton cho mùa hè."));
    }

    @Test
    void detectsPriceTiersAndAmountClues() {
        assertTrue(PriceMentions.hasPriceLevel("Tìm vải giá rẻ"));
        assertTrue(PriceMentions.hasAmountClue("giá khoảng hai trăm nghìn"));
        assertTrue(!PriceMentions.hasAmountClue("Tìm vải cotton cho mùa hè."));
    }
}
