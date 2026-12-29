# Что включено в FFmpeg: только чтение файлов и звуковые декодеры, без видео, сети и записи.
demuxers=aac,ac3,aiff,amr,amrnb,amrwb,ape,asf,au,avi,caf,dss,dts,eac3,flac,flv,gsm,matroska,mov,mp3,mpegps,mpegts,ogg,tta,voc,w64,wav,wv
decoders=aac,aac_latm,ac3,eac3,alac,amrnb,amrwb,ape,dca,dss_sp,flac,gsm,gsm_ms,mp1float,mp2float,mp3float,opus,speex,truehd,tta,vorbis,wavpack
decoders+=,wmav1,wmav2,wmapro,wmalossless,wmavoice,adpcm_ima_wav,adpcm_ima_qt,adpcm_ms,adpcm_g722,adpcm_g726,adpcm_g726le,adpcm_yamaha,g723_1,g729
decoders+=,pcm_alaw,pcm_mulaw,pcm_bluray,pcm_dvd,pcm_f32be,pcm_f32le,pcm_f64be,pcm_f64le,pcm_s16be,pcm_s16le,pcm_s24be,pcm_s24le,pcm_s32be,pcm_s32le,pcm_s8,pcm_u8
parsers=aac,aac_latm,ac3,amr,dca,flac,g723_1,g729,gsm,mlp,mpegaudio,opus,vorbis
parts=(--disable-everything --disable-autodetect --disable-programs --disable-doc --disable-network --disable-debug
  --disable-avdevice --disable-avfilter --disable-swscale --enable-swresample --disable-iconv
  "--enable-demuxer=$demuxers" "--enable-decoder=$decoders" "--enable-parser=$parsers")
