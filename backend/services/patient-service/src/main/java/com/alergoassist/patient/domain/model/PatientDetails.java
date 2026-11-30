package com.alergoassist.patient.domain.model;

import java.time.LocalDate;
import java.util.Locale;
import java.util.regex.Pattern;

public record PatientDetails(
        DocumentType documentType, String documentNumber, String firstName, String lastName,
        LocalDate birthDate, PatientSex sex, String email, String phone, String address,
        String emergencyContactName, String emergencyContactPhone, String guardianName, String guardianPhone) {

    private static final Pattern OUTER_SPACE = Pattern.compile("^\\p{IsWhite_Space}+|\\p{IsWhite_Space}+$");
    private static final String EMAIL_ATOM = "[\\p{L}\\p{N}!#$%&'*+/=?^_\\x60{|}~-]+";
    private static final String EMAIL_LABEL = "[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]*[\\p{L}\\p{N}])?";
    private static final Pattern EMAIL = Pattern.compile(
            EMAIL_ATOM + "(?:\\." + EMAIL_ATOM + ")*@" + EMAIL_LABEL + "(?:\\." + EMAIL_LABEL + ")+");
    private static final Pattern PHONE = Pattern.compile("\\+?(?:[0-9]+|\\([0-9]+\\))(?:[ .-]?(?:[0-9]+|\\([0-9]+\\)))*");

    PatientDetails validated(LocalDate today) {
        if (documentType == null || birthDate == null || sex == null) {
            throw new InvalidPatient("Document type, birth date and sex are required.");
        }
        if (birthDate.isAfter(today)) {
            throw new InvalidPatient("Birth date cannot be in the future.");
        }
        if (birthDate.getYear() < 1) {
            throw new InvalidPatient("Birth date must use a positive calendar year.");
        }
        String number = required(strip(documentNumber).toUpperCase(Locale.ROOT), 30, "Document number");
        if (documentType == DocumentType.NATIONAL_ID && !validEcuadorianId(number)) {
            throw new InvalidPatient("National ID must be a valid Ecuadorian ten-digit identification number.");
        }

        String guardian = optional(guardianName, 150, "Guardian name");
        String guardianTelephone = telephone(guardianPhone, "Guardian phone");
        if (today.isBefore(birthDate.plusYears(18)) && (guardian == null || guardianTelephone == null)) {
            throw new InvalidPatient("Patients under 18 require a guardian name and phone.");
        }

        return new PatientDetails(documentType, number, required(firstName, 100, "First name"),
                required(lastName, 100, "Last name"), birthDate, sex, emailAddress(email),
                telephone(phone, "Phone"), optional(address, 255, "Address"),
                optional(emergencyContactName, 150, "Emergency contact name"),
                telephone(emergencyContactPhone, "Emergency contact phone"), guardian, guardianTelephone);
    }

    static String required(String value, int limit, String label) {
        String result = optional(value, limit, label);
        if (result == null) {
            throw new InvalidPatient(label + " is required.");
        }
        return result;
    }

    static String optional(String value, int limit, String label) {
        String result = strip(value);
        if (result.indexOf(0) >= 0 || result.codePointCount(0, result.length()) > limit) {
            throw new InvalidPatient(label + " has an invalid length or character.");
        }
        return result.isEmpty() ? null : result;
    }

    private static String strip(String value) {
        return value == null ? "" : OUTER_SPACE.matcher(value).replaceAll("");
    }

    private static String emailAddress(String value) {
        if (value == null) {
            return null;
        }
        String email = required(value, 254, "Email");
        if (!EMAIL.matcher(email).matches() || email.indexOf('@') > 64
                || email.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidPatient("Email format is invalid.");
        }
        return email;
    }

    private static String telephone(String value, String label) {
        if (value == null) {
            return null;
        }
        String phone = required(value, 30, label);
        long digits = phone.chars().filter(character -> character >= '0' && character <= '9').count();
        if (digits < 7 || digits > 15 || !PHONE.matcher(phone).matches()) {
            throw new InvalidPatient(label + " format is invalid.");
        }
        return phone;
    }

    private static boolean validEcuadorianId(String number) {
        if (!number.matches("[0-9]{10}")) {
            return false;
        }
        int prefix = Integer.parseInt(number.substring(0, 2));
        int third = number.charAt(2) - '0';
        if (!((prefix >= 1 && prefix <= 24 && third <= 5) || (prefix == 30 && (third == 4 || third == 5)))) {
            return false;
        }
        int sum = 0;
        for (int index = 0; index < 9; index++) {
            int digit = number.charAt(index) - '0';
            int weighted = index % 2 == 0 ? digit * 2 : digit;
            sum += weighted > 9 ? weighted - 9 : weighted;
        }
        return (10 - sum % 10) % 10 == number.charAt(9) - '0';
    }
}
