package com.loki.agent.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAndFilterTest {
    @Test fun numbersMatchAcrossFormats() {
        assertTrue(PhoneNumbers.same("+91 98765 43210", "09876543210"))
        assertTrue(PhoneNumbers.same("9876543210", "+919876543210"))
        assertFalse(PhoneNumbers.same("+919876543210", "+919876543211"))
        assertFalse(PhoneNumbers.same("", "9876543210"))
        assertFalse(PhoneNumbers.same(null, null))
    }

    @Test fun mobileVsSenderId() {
        assertTrue(PhoneNumbers.looksLikeMobile("+919876543210"))
        assertFalse(PhoneNumbers.looksLikeMobile("VM-HDFCBK"))
        assertFalse(PhoneNumbers.looksLikeMobile("56767"))
    }

    @Test fun sensitiveTexts() {
        assertTrue(SensitiveFilter.isSensitive("Your OTP is 482913. Do not share it."))
        assertTrue(SensitiveFilter.isSensitive("123456 is your verification code for Amazon"))
        assertTrue(SensitiveFilter.isSensitive("Rs.500 debited from A/c XX1234 on 29-11"))
        assertFalse(SensitiveFilter.isSensitive("Hey, class moved to 2pm tomorrow"))
        assertFalse(SensitiveFilter.isSensitive("Call me at 5"))
    }
}
