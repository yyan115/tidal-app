#!/usr/bin/env bash
# Switches the animations of the emulator off for the device tests.
#
# Android 10 is the exception. When a window moves while window animations are off, Android 10 divides the time of the move by its length, which is zero then
# (MoveAnimationSpec in WindowState.java). The window gets no position, and the display service of Android ends now and then while it reads it
# ("ubsan: add-overflow" in Layer::fillInputInfo), which takes the whole system with it. A phone does not, because its processor makes a zero of no number.
# So the window animations of Android 10 stay on at a hundredth of their length, which is a few milliseconds and over within a frame.
set -u

window=0
[ "$(timeout 30 adb shell getprop ro.build.version.sdk | tr -d '\r')" != 29 ] || window=0.01
timeout 30 adb shell settings put global window_animation_scale "$window"
for setting in transition_animation_scale animator_duration_scale; do
  timeout 30 adb shell settings put global "$setting" 0
done
