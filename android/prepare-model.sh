#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
cache=build/speech-downloads
assets=app/src/main/assets/gigaam
libs=app/libs
voice=app/src/main/assets/voice
archive=sherpa-onnx-nemo-transducer-punct-giga-am-v3-russian-2025-12-16
base=https://github.com/k2-fsa/sherpa-onnx/releases/download
mkdir -p "$cache" "$assets" "$libs" "$voice"

download() {
    local url=$1 file=$2
    if [[ ! -s "$file" ]]; then
        curl --fail --location --retry 3 --silent --show-error "$url" -o "$file.part"
        mv "$file.part" "$file"
    fi
}

verify() {
    local file=$1 expected=$2 actual
    actual=$(openssl dgst -sha256 -r "$file")
    if [[ "${actual%% *}" != "$expected" ]]; then
        rm -f "$file"
        echo "Checksum failed for $file. Run the build again to retry the download." >&2
        exit 1
    fi
}

download "$base/v2.0.3/sherpa-onnx-2.0.3.aar" "$cache/sherpa-onnx.aar"
verify "$cache/sherpa-onnx.aar" 4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
desktop=${SCREENSCRIBE_CACHE:-$HOME/.cache/screenscribe}/$archive
if [[ ! -s "$desktop/encoder.int8.onnx" ]]; then
    download "$base/asr-models/$archive.tar.bz2" "$cache/gigaam.tar.bz2"
    verify "$cache/gigaam.tar.bz2" f9620a0099019c6afcee26525ef9ed3297fa50dd5691c1902af0c948fc1a470b
fi

download "$base/speaker-recongition-models/nemo_en_titanet_small.onnx" "$cache/titanet.onnx"
verify "$cache/titanet.onnx" ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e
download "$base/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2" "$cache/segmentation.tar.bz2"
verify "$cache/segmentation.tar.bz2" 24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488

stage=$(mktemp -d "$cache/assets.XXXXXX")
trap 'rm -rf "$stage"' EXIT
if [[ -s "$desktop/encoder.int8.onnx" ]]; then
    # The desktop app already unpacked the same release: reuse it instead of a 230 MB download.
    cp "$desktop/encoder.int8.onnx" "$desktop/decoder.onnx" "$desktop/joiner.onnx" "$desktop/tokens.txt" "$stage/"
else
    tar -xjf "$cache/gigaam.tar.bz2" -C "$stage" --strip-components=1 \
        "$archive/encoder.int8.onnx" "$archive/decoder.onnx" \
        "$archive/joiner.onnx" "$archive/tokens.txt"
fi
cp "$cache/sherpa-onnx.aar" "$libs/sherpa-onnx.aar"
mv "$stage/"* "$assets/"
tar -xOf "$cache/segmentation.tar.bz2" sherpa-onnx-pyannote-segmentation-3-0/model.onnx > "$stage/segmentation.onnx"
mv "$stage/segmentation.onnx" "$voice/segmentation.onnx"
cp "$cache/titanet.onnx" "$voice/nemo_en_titanet_small.onnx"
