/* SPDX-License-Identifier: Apache-2.0 */
package com.android.server.vibrator;

import static android.os.Vibrator.VIBRATION_EFFECT_SUPPORT_YES;

import android.hardware.vibrator.IVibrator;
import android.os.SystemProperties;
import android.os.VibrationEffect;
import android.os.VibratorInfo;
import android.os.vibrator.PrebakedSegment;
import android.os.vibrator.PrimitiveSegment;
import android.os.vibrator.StepSegment;
import android.os.vibrator.VibrationEffectSegment;

import java.util.ArrayList;
import java.util.List;

/**
 * Adapts unsupported primitives and short buzz StepSegment runs into crisp hardware LRA
 * PrebakedSegments on vibrators that support hardware prebaked effects (e.g. Xiaomi AGM LRA HAL)
 * without CAP_COMPOSE_EFFECTS, eliminating ERM/rotor-motor-like buzzing on UI, fingerprint,
 * keyboard, and notification haptics.
 */
final class LraPrebakedAdapter implements VibrationSegmentsAdapter {
    private static final long MAX_PREBAKED_RUN_MS = 450L;
    private final boolean mPreserveWaveforms = SystemProperties.getBoolean(
            "ro.cloyuri.compat.preserve_vibration_waveforms", false);

    @Override
    public int adaptToVibrator(VibratorInfo info, List<VibrationEffectSegment> segments,
            int repeatIndex) {
        if (segments.isEmpty()) {
            return repeatIndex;
        }
        if (!info.hasCapability(IVibrator.CAP_PERFORM_CALLBACK)
                || info.hasCapability(IVibrator.CAP_COMPOSE_EFFECTS)
                || info.isEffectSupported(VibrationEffect.EFFECT_CLICK)
                        != VIBRATION_EFFECT_SUPPORT_YES
                || info.isEffectSupported(VibrationEffect.EFFECT_TICK)
                        != VIBRATION_EFFECT_SUPPORT_YES) {
            return repeatIndex;
        }

        List<VibrationEffectSegment> out = new ArrayList<>(segments.size());
        int newRepeatIndex = -1;
        int n = segments.size();
        int i = 0;

        while (i < n) {
            if (i == repeatIndex && newRepeatIndex < 0) {
                newRepeatIndex = out.size();
            }
            VibrationEffectSegment seg = segments.get(i);

            if (seg instanceof PrimitiveSegment primitive
                    && !info.isPrimitiveSupported(primitive.getPrimitiveId())) {
                int delay = primitive.getDelay();
                if (delay > 0) {
                    out.add(new StepSegment(0f, delay));
                }
                int effectId = mapPrimitiveToEffect(info, primitive.getPrimitiveId());
                int strength = strengthFromAmplitude(primitive.getScale());
                out.add(new PrebakedSegment(effectId, /* fallback= */ false, strength));
                i++;
                continue;
            }

            if (!mPreserveWaveforms && seg instanceof StepSegment step && isActiveStep(step)) {
                int runStart = i;
                long totalDuration = 0L;
                float peakAmp = 0f;
                boolean crossesRepeat = false;

                while (i < n && segments.get(i) instanceof StepSegment cur && isActiveStep(cur)) {
                    if (i == repeatIndex && i > runStart) {
                        crossesRepeat = true;
                        break;
                    }
                    totalDuration += cur.getDuration();
                    float amp = cur.getAmplitude();
                    if (amp < 0f) {
                        amp = 0.85f;
                    }
                    if (amp > peakAmp) {
                        peakAmp = amp;
                    }
                    i++;
                }

                if (!crossesRepeat && totalDuration > 0L && totalDuration <= MAX_PREBAKED_RUN_MS) {
                    int effectId = mapStepRunToEffect(info, totalDuration, peakAmp);
                    int strength = strengthFromDurationAndAmp(totalDuration, peakAmp);
                    out.add(new PrebakedSegment(effectId, /* fallback= */ false, strength));
                } else {
                    for (int j = runStart; j < i; j++) {
                        out.add(segments.get(j));
                    }
                }
                continue;
            }

            out.add(seg);
            i++;
        }

        segments.clear();
        segments.addAll(out);
        return repeatIndex >= 0 && newRepeatIndex >= 0 && newRepeatIndex < segments.size()
                ? newRepeatIndex
                : -1;
    }

    private static boolean isActiveStep(StepSegment step) {
        if (step.getDuration() <= 0) {
            return false;
        }
        float amp = step.getAmplitude();
        return amp < 0f || amp > 0f;
    }

    private static int pickSupported(VibratorInfo info, int preferred, int fallback) {
        return info.isEffectSupported(preferred) == VIBRATION_EFFECT_SUPPORT_YES
                ? preferred
                : fallback;
    }

    private static int mapPrimitiveToEffect(VibratorInfo info, int primitiveId) {
        return switch (primitiveId) {
            case VibrationEffect.Composition.PRIMITIVE_TICK,
                 VibrationEffect.Composition.PRIMITIVE_LOW_TICK ->
                    VibrationEffect.EFFECT_TICK;
            case VibrationEffect.Composition.PRIMITIVE_THUD ->
                    pickSupported(info, VibrationEffect.EFFECT_THUD,
                            pickSupported(info, VibrationEffect.EFFECT_HEAVY_CLICK,
                                    VibrationEffect.EFFECT_CLICK));
            case VibrationEffect.Composition.PRIMITIVE_QUICK_RISE ->
                    pickSupported(info, VibrationEffect.EFFECT_POP, VibrationEffect.EFFECT_CLICK);
            case VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
                 VibrationEffect.Composition.PRIMITIVE_SLOW_RISE ->
                    pickSupported(info, VibrationEffect.EFFECT_HEAVY_CLICK,
                            VibrationEffect.EFFECT_CLICK);
            case VibrationEffect.Composition.PRIMITIVE_SPIN ->
                    pickSupported(info, VibrationEffect.EFFECT_DOUBLE_CLICK,
                            VibrationEffect.EFFECT_CLICK);
            default -> VibrationEffect.EFFECT_CLICK;
        };
    }

    private static int mapStepRunToEffect(VibratorInfo info, long durationMs, float peakAmp) {
        if (durationMs <= 12L || (durationMs <= 22L && peakAmp < 0.45f)) {
            return VibrationEffect.EFFECT_TICK;
        }
        if (durationMs <= 38L) {
            return VibrationEffect.EFFECT_CLICK;
        }
        if (durationMs <= 75L) {
            return pickSupported(info, VibrationEffect.EFFECT_HEAVY_CLICK,
                    VibrationEffect.EFFECT_CLICK);
        }
        if (durationMs <= 130L) {
            return pickSupported(info, VibrationEffect.EFFECT_THUD,
                    pickSupported(info, VibrationEffect.EFFECT_HEAVY_CLICK,
                            VibrationEffect.EFFECT_CLICK));
        }
        return pickSupported(info, VibrationEffect.EFFECT_DOUBLE_CLICK,
                pickSupported(info, VibrationEffect.EFFECT_HEAVY_CLICK,
                        VibrationEffect.EFFECT_CLICK));
    }

    private static int strengthFromAmplitude(float amp) {
        if (amp < 0.45f) {
            return VibrationEffect.EFFECT_STRENGTH_LIGHT;
        }
        if (amp < 0.80f) {
            return VibrationEffect.EFFECT_STRENGTH_MEDIUM;
        }
        return VibrationEffect.EFFECT_STRENGTH_STRONG;
    }

    private static int strengthFromDurationAndAmp(long durationMs, float peakAmp) {
        if (durationMs > 130L) {
            return VibrationEffect.EFFECT_STRENGTH_STRONG;
        }
        return strengthFromAmplitude(peakAmp);
    }
}
