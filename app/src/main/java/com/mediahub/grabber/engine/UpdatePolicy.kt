package com.mediahub.grabber.engine

import java.security.MessageDigest

/** Identity preflight only; Android's installer verifies the archive's cryptographic validity. */
object UpdatePolicy {
    fun accepts(installedPackage: String, installedVersion: Long, installedSigners: List<ByteArray>,
                candidatePackage: String, candidateVersion: Long, candidateSigners: List<ByteArray>): Boolean =
        installedPackage == candidatePackage && candidateVersion > installedVersion &&
            installedSigners.isNotEmpty() && installedSigners.size == candidateSigners.size &&
            candidateSigners.all { candidate -> installedSigners.any { MessageDigest.isEqual(it, candidate) } } &&
            installedSigners.all { installed -> candidateSigners.any { MessageDigest.isEqual(it, installed) } }
}
