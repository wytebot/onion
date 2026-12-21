# Adaptive Sonic Engine

Added an allocation-free output DSP stage in the native mixer. It runs after the master limiter and live-monitor summing, so both playback and live monitoring use the selected output profile; raw microphone capture and exported source recordings remain untouched.

Profiles: Auto (route-resolved by Android), phone speaker, earpiece, headphones, and external speaker. Android AudioDeviceCallback re-evaluates the route when devices are connected or removed. The setting is persisted in SharedPreferences.

The DSP uses fixed-state one-pole low/mid separation, restrained profile-specific tonal shaping, a slow level rider that does not lift quiet noise, a soft knee, and a -1 dBFS sample ceiling. It allocates no memory and takes no locks in the audio callback.

Limitations: Android's public output-device list does not reliably distinguish every Bluetooth headphone from Bluetooth speaker. Auto mode uses device type and product-name hints; the manual profile selector is available as an override. This is not a calibrated SPL loudness guarantee and cannot overcome physical transducer limits.
