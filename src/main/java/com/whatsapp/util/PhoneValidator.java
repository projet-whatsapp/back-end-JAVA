package com.whatsapp.util;

import java.util.regex.Pattern;

public final class PhoneValidator {

    public static final String PHONE_REGEX = "^\\+?[0-9]{8,15}$";
    public static final String PHONE_ERROR_MESSAGE =
            "Enter a valid phone number: 8–15 digits with an optional leading + (e.g. +212600000001).";
    public static final String PHONE_HINT = "8–15 digits, optional leading +";

    private static final Pattern PHONE_PATTERN = Pattern.compile(PHONE_REGEX);

    private PhoneValidator() {
    }

    public static boolean isValid(String phoneNumber) {
        return phoneNumber != null && PHONE_PATTERN.matcher(phoneNumber.trim()).matches();
    }

    public static String normalize(String phoneNumber) {
        return phoneNumber == null ? "" : phoneNumber.trim();
    }
}
