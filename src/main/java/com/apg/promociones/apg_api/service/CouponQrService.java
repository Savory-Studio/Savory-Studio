package com.apg.promociones.apg_api.service;

import com.apg.promociones.apg_api.exception.BadRequestException;
import com.apg.promociones.apg_api.exception.ResourceNotFoundException;
import com.apg.promociones.apg_api.model.Coupon;
import com.apg.promociones.apg_api.repository.CouponRepository;
import com.apg.promociones.apg_api.util.QrCodeGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.regex.Pattern;

/**
 * Generates QR code PNG images on the fly for coupons owned by the authenticated customer.
 */
@Service
@RequiredArgsConstructor
public class CouponQrService {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    );

    private final CouponRepository couponRepository;
    private final QrCodeGenerator qrCodeGenerator;

    /**
     * Canonical MVP flow (APG-81): validates UUID format and ownership of the coupon resolved by
     * {@code couponHash}, and encodes exclusively its persisted {@code coupon_hash} into a PNG QR.
     */
    @Transactional(readOnly = true)
    public byte[] generateCouponQrPng(String couponHash, Integer authenticatedUserId) {
        if (couponHash == null || couponHash.isBlank() || !UUID_PATTERN.matcher(couponHash.trim()).matches()) {
            throw new BadRequestException("The couponHash must be a valid UUID.");
        }

        String normalizedHash = couponHash.trim();
        Coupon coupon = couponRepository.findByCouponHash(normalizedHash)
                .orElseThrow(() -> new ResourceNotFoundException("Coupon not found."));

        verifyOwnership(coupon, authenticatedUserId);
        return qrCodeGenerator.generatePng(coupon.getCouponHash());
    }

    /**
     * Legacy compatibility flow: resolves coupon by numeric {@code couponId}.
     */
    @Deprecated
    @Transactional(readOnly = true)
    public byte[] generateCouponQrPng(Integer couponId, Integer authenticatedUserId) {
        if (couponId == null || couponId <= 0) {
            throw new BadRequestException("The couponId must be a positive integer.");
        }

        Coupon coupon = couponRepository.findById(couponId)
                .orElseThrow(() -> new ResourceNotFoundException("Coupon not found."));

        verifyOwnership(coupon, authenticatedUserId);

        String couponHash = coupon.getCouponHash();
        if (couponHash == null || couponHash.isBlank()) {
            throw new IllegalStateException("Coupon hash is not available.");
        }

        return qrCodeGenerator.generatePng(couponHash);
    }

    private void verifyOwnership(Coupon coupon, Integer authenticatedUserId) {
        Integer ownerId = coupon.getUser() != null ? coupon.getUser().getId() : null;
        if (ownerId == null || !ownerId.equals(authenticatedUserId)) {
            throw new AccessDeniedException(
                    "Acceso denegado: no tiene permiso para consultar el QR de este cupón.");
        }
    }
}