Optional local proofreading · Android

rec-v4.onnx (unaltered recognition weights, includes character metadata).
Converted by RapidOCR from the official PaddleOCR PP-OCRv4 recognition model
to ONNX. Upstream model weights copyright Baidu and/or the applicable
PaddleOCR rights holders. Conversion and packaging by the RapidOCR Authors.
Apache License 2.0, see Apache-2.0.license. No endorsement is implied.
https://github.com/PaddlePaddle/PaddleOCR
https://github.com/RapidAI/RapidOCR/blob/main/python/MODEL_LICENSES.md
https://github.com/RapidAI/RapidOCR/blob/main/python/rapidocr/default_models.yaml
Key: ch_PP-OCRv4_rec_mobile (ONNX)
Distribution: rapidocr-onnxruntime 1.4.4, ch_PP-OCRv4_rec_infer.onnx
https://pypi.org/project/rapidocr-onnxruntime/1.4.4/
SHA-256 48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b

ONNX Runtime Android 1.23.2
Copyright (c) Microsoft Corporation. MIT License, see ORT-LICENSE.license.
https://github.com/microsoft/onnxruntime/tree/v1.23.2
See ORT-ThirdPartyNotices.license for the accompanying third-party notices.

labels.utf8 is an exact UTF-8 copy of the ONNX model's embedded "character"
metadata, not a separate font or downloaded dictionary. It is stored separately
to preserve non-BMP code points across JNI. Its order must match the model.
SHA-256 28b2362ad4ab2dc38769aa72feb535e3a9ddb3fd2a7585a05920e6393b1dc7f7
