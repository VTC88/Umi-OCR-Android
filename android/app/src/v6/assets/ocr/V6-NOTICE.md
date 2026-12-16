轻描 · PP-OCRv6 offline recognition

PP-OCRv6_det_tiny.onnx · PP-OCRv6_rec_small.onnx · embedded recognition alphabet
Unmodified ONNX conversions by RapidOCR Authors of models distributed by PaddleOCR.
Copyright Baidu and the respective PaddleOCR and RapidOCR rights holders.
Apache License 2.0, included as Apache-2.0.license. No endorsement implied.
The V6 desktop reference was RapidOCR 3.10.1 (detector normalization, DB
thresholds, unclip distance, BGR recognition, rotation and greedy CTC).
The local Kotlin implementation uses bounded CPU inference, independent
connected components and affine sampling. It is not upstream RapidOCR.
No separate OCR dictionary or font. The UTF-8 labels in this APK are a
byte-exact extract of the recognizer's "character" metadata.

https://github.com/PaddlePaddle/PaddleOCR
https://github.com/RapidAI/RapidOCR/blob/main/python/MODEL_LICENSES.md
https://github.com/RapidAI/RapidOCR/blob/main/python/rapidocr/default_models.yaml
https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/det/PP-OCRv6_det_tiny.onnx
SHA256 f42c0fbd294d95eac1a550e131b277dac97462c8025fa4b6c3cec1b7894bd3d5
https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/rec/PP-OCRv6_rec_small.onnx
SHA256 6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884
labels-v6.utf8 SHA256 f7aa897ca828a4c7c9e2739c30f9161a33306d532f020bcdb91dcfb664a5507e

See also NOTICE.md for ONNX Runtime and the user-invoked v4 proofreader.
