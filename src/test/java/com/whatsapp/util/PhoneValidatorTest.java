package com.whatsapp.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PhoneValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "0611111112",
            "2126000000",
            "+212600000001",
            "123456789012345",
            "+123456789012345",
            "  +212600000001  "
    })
    void acceptsEightToFifteenDigitsWithOptionalPlus(String phone) {
        assertTrue(PhoneValidator.isValid(phone));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "1234567",
            "1234567890123456",
            "+1234567890123456",
            "++212600000001",
            "06 11 11 11 12",
            "06123A5678",
            "+",
            "phone"
    })
    void rejectsMalformedOrOutOfRangeNumbers(String phone) {
        assertFalse(PhoneValidator.isValid(phone));
    }

    @Test
    void rejectsNull() {
        assertFalse(PhoneValidator.isValid(null));
        assertEquals("", PhoneValidator.normalize(null));
    }

    @Test
    void normalizesSurroundingWhitespace() {
        assertEquals("+212600000001", PhoneValidator.normalize("  +212600000001 "));
    }
}
