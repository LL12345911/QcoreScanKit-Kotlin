/*
 * QCReedSolomon.kt
 * QcoreScanKit-Kotlin
 *
 * GF(2^8) 有限域（本原多项式 0x11D）与 Reed-Solomon 编解码：
 * 硬判决 Berlekamp-Massey + Chien 搜索 + Forney 误差求值，以及基于逐码字置信度的软擦除重试。
 * 等价移植自 iOS Core/Decoder/QCGF256.h 与 QCReedSolomon.h。
 */
package com.qcorescankit.core.decoder

/** GF(2^8) 查找表初始化（本原多项式 0x11D，指数表扩展至 512 便于累加对数索引）。 */
private val QC_GF_TABLES: Pair<IntArray, IntArray> = run {
    val exp = IntArray(512)
    val log = IntArray(256)
    var x = 1
    for (i in 0 until 255) {
        exp[i] = x
        log[x] = i
        x = x shl 1
        if (x and 0x100 != 0) x = x xor 0x11D
    }
    for (i in 255 until 512) exp[i] = exp[i - 255]
    Pair(exp, log)
}

/** GF(2^8) 指数表（长度 512，值为 0..255，便于累加对数索引）。 */
val QC_GF_EXP: IntArray = QC_GF_TABLES.first

/** GF(2^8) 对数表（值为 0..254，QCGLog[0] 未使用）。 */
val QC_GF_LOG: IntArray = QC_GF_TABLES.second

/** GF 加法（异或）。 */
fun qcGFAdd(a: Int, b: Int): Int = a xor b

/**
 * GF 乘法，通过指数/对数表查表实现。
 * @param a 第一操作数（0..255）。
 * @param b 第二操作数（0..255）。
 * @return 乘积（0..255）；任一操作数为 0 时返回 0。
 */
fun qcGFMul(a: Int, b: Int): Int =
    if (a == 0 || b == 0) 0 else QC_GF_EXP[QC_GF_LOG[a] + QC_GF_LOG[b]].toInt() and 0xFF

/**
 * GF 除法。
 * @param a 被除数（0..255）。
 * @param b 除数（0..255），不得为 0。
 * @return 商（0..255）；a 为 0 时返回 0。
 */
fun qcGFDiv(a: Int, b: Int): Int =
    if (a == 0) 0 else QC_GF_EXP[QC_GF_LOG[a] - QC_GF_LOG[b] + 255].toInt() and 0xFF

/** GF 逆元。 */
fun qcGFInv(a: Int): Int = QC_GF_EXP[255 - QC_GF_LOG[a]].toInt() and 0xFF

/** GF 幂运算，指数对 255 取模。 */
fun qcGFPow(a: Int, n: Int): Int {
    if (n == 0) return 1
    if (a == 0) return 0
    var m = n % 255
    if (m < 0) m += 255
    return QC_GF_EXP[(QC_GF_LOG[a] * m) % 255].toInt() and 0xFF
}

/** GF 多项式相加，结果长度为两输入长度的最大值。 */
fun qcGFPolyAdd(a: ByteArray, b: ByteArray): ByteArray {
    val n = maxOf(a.size, b.size)
    val out = ByteArray(n)
    System.arraycopy(a, 0, out, 0, a.size)
    for (i in b.indices) out[i] = (out[i].toInt() xor b[i].toInt()).toByte()
    return out
}

/** GF 多项式标量乘。 */
fun qcGFPolyScale(p: ByteArray, s: Int): ByteArray =
    ByteArray(p.size) { i -> if (s == 0) 0 else qcGFMul(p[i].toInt() and 0xFF, s).toByte() }

/** GF 多项式相乘。 */
fun qcGFPolyMul(a: ByteArray, b: ByteArray): ByteArray {
    if (a.isEmpty() || b.isEmpty()) return ByteArray(0)
    val out = ByteArray(a.size + b.size - 1)
    for (i in a.indices) {
        val av = a[i].toInt() and 0xFF
        if (av == 0) continue
        for (j in b.indices) {
            val bv = b[j].toInt() and 0xFF
            if (bv != 0) out[i + j] = (out[i + j].toInt() xor qcGFMul(av, bv)).toByte()
        }
    }
    return out
}

/** 霍纳法多项式求值。 */
fun qcGFPolyEval(p: ByteArray, x: Int): Int {
    if (p.isEmpty()) return 0
    if (x == 0) return p[0].toInt() and 0xFF
    var res = 0
    for (i in p.size - 1 downTo 0) {
        res = qcGFMul(res, x) xor (p[i].toInt() and 0xFF)
    }
    return res
}

/**
 * 生成 RS 纠错生成多项式 ∏(x - α^i)，i = 0..degree-1。
 * @param degree 纠错码字数量（每块 RS 校验字节数）。
 * @return 长度为 degree + 1 的首一多项式系数（降幂在前）。
 */
fun qcRSGeneratorPoly(degree: Int): ByteArray {
    var g = byteArrayOf(1)
    for (i in 0 until degree) {
        g = qcGFPolyMul(g, byteArrayOf(1, QC_GF_EXP[i].toByte()))
    }
    return g
}

/**
 * 对数据码字计算 RS 纠错码字并追加到末尾。
 * @param data 数据码字数组。
 * @param ecCount 每块纠错码字数量。
 * @return 数据码字 + 纠错码字组成的完整码字块。
 */
fun qcRSEncodeBlock(data: ByteArray, ecCount: Int): ByteArray {
    val gen = qcRSGeneratorPoly(ecCount)
    val out = ByteArray(data.size + ecCount)
    System.arraycopy(data, 0, out, 0, data.size)
    for (i in data.indices) {
        val coef = out[i].toInt() and 0xFF
        if (coef == 0) continue
        for (j in 1 until gen.size) {
            out[i + j] = (out[i + j].toInt() xor qcGFMul(gen[j].toInt() and 0xFF, coef)).toByte()
        }
    }
    val ec = ByteArray(ecCount) { out[data.size + it] }
    System.arraycopy(data, 0, out, 0, data.size)
    System.arraycopy(ec, 0, out, data.size, ecCount)
    return out
}

/** 计算 nEC 个校验子；任一非零返回 true，结果写入 dst。 */
private fun computeSyndromes(codewords: ByteArray, n: Int, nEC: Int, dst: ByteArray): Boolean {
    var anyNonZero = 0
    for (j in 0 until nEC) {
        var s = 0
        for (i in 0 until n) {
            val cw = codewords[i].toInt() and 0xFF
            if (s != 0) s = QC_GF_EXP[QC_GF_LOG[s] + j].toInt() and 0xFF
            s = s xor cw
        }
        dst[j] = s.toByte()
        anyNonZero = anyNonZero or s
    }
    return anyNonZero != 0
}

private fun polyDegree(p: ByteArray, len: Int): Int {
    for (i in len - 1 downTo 0) if (p[i].toInt() != 0) return i
    return -1
}

/** 将多项式乘以 (x + xCoef)，长度受 maxLen 限制（maxLen <= 0 表示不限制）。 */
private fun mulLinearInPlace(p: ByteArray, curLen: Int, xCoef: Int, maxLen: Int): Int {
    var newLen = curLen + 1
    if (maxLen > 0 && newLen > maxLen) newLen = maxLen
    if (newLen > curLen) p[newLen - 1] = 0
    for (i in newLen - 1 downTo 1) {
        val prev = p[i - 1].toInt() and 0xFF
        if (prev != 0) p[i] = (p[i].toInt() xor qcGFMul(prev, xCoef)).toByte()
    }
    return newLen
}

/** 以对数形式 logX 求多项式值（Horner 的对数优化）。 */
private fun evalPolyLog(p: ByteArray, deg: Int, logX: Int): Int {
    if (deg < 0) return 0
    var acc = p[deg].toInt() and 0xFF
    for (i in deg - 1 downTo 0) {
        if (acc != 0) acc = QC_GF_EXP[QC_GF_LOG[acc] + logX].toInt() and 0xFF
        acc = acc xor (p[i].toInt() and 0xFF)
    }
    return acc
}

private object RSError {
    const val NONE = 0
    const val UNCORRECTABLE = 3
    const val SYNDROME_CHECK_FAIL = 4
}

/**
 * 在已知擦除位置集合的基础上，用 Berlekamp-Massey 求未知错误定位多项式，
 * 经 Chien 搜索与 Forney 公式修正码字，并重新计算校验子做零误报验证。
 * @param out 待修正的码字数组（原地修改）。
 * @param n 码字长度。
 * @param nEC 纠错码字数量。
 * @param syndromes 预计算的校验子数组。
 * @param gamma 已知擦除定位多项式 Γ(x)。
 * @param modSyn 修正后的校验子 U(x) = S(x) * Γ(x) mod x^nEC。
 * @param erased 每个位置是否为已知擦除的布尔数组。
 * @param erasures 已知擦除位置下标数组。
 * @param e 已知擦除数量。
 * @return 纠错结果码（0 = 成功）。
 */
private fun decodeRSWithSyndromes(
    out: ByteArray, n: Int, nEC: Int,
    syndromes: ByteArray, gamma: ByteArray, modSyn: ByteArray,
    erased: BooleanArray, erasures: IntArray, e: Int
): Int {
    val m = nEC - e
    val uStart = e
    val cBuf = ByteArray(256)
    val bBuf = ByteArray(256)
    val tBuf = ByteArray(256)
    cBuf[0] = 1
    bBuf[0] = 1
    var cLen = 1
    var bLen = 1
    var l = 0
    var step = 1
    var b = 1

    // Berlekamp-Massey 迭代求未知错误定位多项式 C(x)
    for (k in 0 until m) {
        var d = modSyn[uStart + k].toInt() and 0xFF
        val limit = minOf(l, cLen - 1)
        for (i in 1..limit) {
            val ci = cBuf[i].toInt() and 0xFF
            val ui = modSyn[uStart + k - i].toInt() and 0xFF
            if (ci != 0 && ui != 0) d = d xor QC_GF_EXP[QC_GF_LOG[ci] + QC_GF_LOG[ui]].toInt()
        }
        if (d == 0) { step++; continue }

        System.arraycopy(cBuf, 0, tBuf, 0, cLen)
        val tLen = cLen
        val scaleLog = QC_GF_LOG[qcGFDiv(d, b)]
        val need = bLen + step
        if (need > cLen) {
            for (i in cLen until need) cBuf[i] = 0
            cLen = need
        }
        for (i in 0 until bLen) {
            val bv = bBuf[i].toInt() and 0xFF
            if (bv != 0) cBuf[i + step] = (cBuf[i + step].toInt() xor QC_GF_EXP[QC_GF_LOG[bv] + scaleLog].toInt()).toByte()
        }
        if (2 * l <= k) {
            l = k + 1 - l
            System.arraycopy(tBuf, 0, bBuf, 0, tLen)
            bLen = tLen
            b = d
            step = 1
        } else {
            step++
        }
    }

    val degErr = polyDegree(cBuf, cLen)
    if (degErr != l || 2 * l > m || cBuf[0].toInt() == 0) return RSError.UNCORRECTABLE

    // 收集已知擦除位置与Chien搜索得到的未知错误位置
    val posBuf = IntArray(256)
    for (i in 0 until e) posBuf[i] = erasures[i]
    var posCount = e

    if (l == 1) {
        val x = qcGFDiv(cBuf[1].toInt() and 0xFF, cBuf[0].toInt() and 0xFF)
        val idx = n - 1 - QC_GF_LOG[x]
        if (idx < 0 || idx >= n || erased[idx]) return RSError.UNCORRECTABLE
        posBuf[posCount++] = idx
    } else if (l > 1) {
        val terms = ByteArray(l + 1)
        System.arraycopy(cBuf, 0, terms, 0, l + 1)
        var unknownFound = 0
        for (idx in n - 1 downTo 0) {
            if (!erased[idx]) {
                var sum = 0
                for (i in 0..l) sum = sum xor terms[i].toInt()
                if (sum == 0) {
                    posBuf[posCount++] = idx
                    unknownFound++
                    if (unknownFound == l) break
                }
            }
            if (idx > 0) {
                for (i in 1..l) {
                    val ti = terms[i].toInt() and 0xFF
                    if (ti != 0) terms[i] = QC_GF_EXP[QC_GF_LOG[ti] + 255 - i].toByte()
                }
            }
        }
        if (unknownFound != l) return RSError.UNCORRECTABLE
    }

    val degLambda = e + l
    if (degLambda == 0) return RSError.NONE

    // 合并总定位多项式 Λ(x) = Γ(x) * C(x)
    val lamBuf = ByteArray(256)
    for (i in 0..e) {
        val gi = gamma[i].toInt() and 0xFF
        if (gi == 0) continue
        val gLog = QC_GF_LOG[gi]
        for (j in 0..l) {
            val cj = cBuf[j].toInt() and 0xFF
            if (cj != 0) lamBuf[i + j] = (lamBuf[i + j].toInt() xor QC_GF_EXP[gLog + QC_GF_LOG[cj]].toInt()).toByte()
        }
    }

    // 误差求值多项式 Ω(x) = S(x) * Λ(x) mod x^nEC
    val omegaBuf = ByteArray(nEC)
    for (i in 0 until nEC) {
        val si = syndromes[i].toInt() and 0xFF
        if (si == 0) continue
        val sLog = QC_GF_LOG[si]
        val maxJ = minOf(degLambda, nEC - 1 - i)
        for (j in 0..maxJ) {
            val lj = lamBuf[j].toInt() and 0xFF
            if (lj != 0) omegaBuf[i + j] = (omegaBuf[i + j].toInt() xor QC_GF_EXP[sLog + QC_GF_LOG[lj]].toInt()).toByte()
        }
    }
    val degOmega = polyDegree(omegaBuf, nEC)

    // Λ'(x)：GF(2^8) 形式导数仅保留奇数次项
    val lpBuf = ByteArray(degLambda)
    var i = 1
    while (i <= degLambda) {
        lpBuf[i - 1] = lamBuf[i]
        i += 2
    }
    val degLP = polyDegree(lpBuf, degLambda)

    // Forney 公式计算误差幅值并修正
    for (k in 0 until posCount) {
        val idx = posBuf[k]
        val pow = n - 1 - idx
        val x = QC_GF_EXP[pow] and 0xFF
        val logXInv = (255 - pow) % 255
        val denom = evalPolyLog(lpBuf, degLP, logXInv)
        if (denom == 0) return RSError.UNCORRECTABLE
        val num = evalPolyLog(omegaBuf, degOmega, logXInv)
        if (num != 0) {
            val errMag = qcGFMul(x, qcGFDiv(num, denom))
            if (errMag != 0) out[idx] = (out[idx].toInt() xor errMag).toByte()
        }
    }

    // 修正后再次验证全部校验子为零，避免将噪声误纠成另一个合法码字
    val postBuf = ByteArray(nEC)
    if (computeSyndromes(out, n, nEC, postBuf)) return RSError.SYNDROME_CHECK_FAIL
    return RSError.NONE
}

/**
 * 已知擦除位置时的 RS 硬判决解码。
 * @param codewords 输入码字数组（长度 1..255，nEC < n）。
 * @param numECCodewords 每块纠错码字数量。
 * @param erasures 已知擦除位置下标数组。
 * @param erasedLimit 擦除位置数量（不超过 numECCodewords）。
 * @return 纠错后的码字数组；无法纠正时返回 null。
 */
fun qcDecodeRS(
    codewords: ByteArray, numECCodewords: Int,
    erasures: IntArray = IntArray(0), erasedLimit: Int = erasures.size
): ByteArray? {
    val n = codewords.size
    if (n == 0 || n > 255 || numECCodewords <= 0 || numECCodewords >= n) return null
    val erased = BooleanArray(n)
    val unique = IntArray(n)
    var e = 0
    for (k in 0 until erasedLimit) {
        val idx = erasures[k]
        if (idx < 0 || idx >= n) return null
        if (!erased[idx]) { erased[idx] = true; unique[e++] = idx }
    }
    if (e > numECCodewords) return null

    val out = codewords.copyOf()
    val syn = ByteArray(256)
    if (!computeSyndromes(out, n, numECCodewords, syn)) return out

    val gamma = ByteArray(256)
    val modSyn = ByteArray(numECCodewords)
    gamma[0] = 1
    var gammaLen = 1
    System.arraycopy(syn, 0, modSyn, 0, numECCodewords)
    for (i in 0 until e) {
        val x = QC_GF_EXP[n - 1 - unique[i]].toInt() and 0xFF
        gammaLen = mulLinearInPlace(gamma, gammaLen, x, 0)
        mulLinearInPlace(modSyn, numECCodewords, x, numECCodewords)
    }
    val err = decodeRSWithSyndromes(out, n, numECCodewords, syn, gamma, modSyn, erased, unique, e)
    return if (err == RSError.NONE) out else null
}

/**
 * 基于逐码字置信度的软擦除 RS 解码：先硬判决，失败后按置信度升序逐个把最低置信字节当作擦除重试。
 * 擦除上限受校验子数量约束（EC >= 12 时 3/4，否则 1/2），避免噪声块被误纠为合法码字。
 * @param codewords 输入码字数组。
 * @param confidences 与码字一一对应的置信度数组（值越小越不可信），可为 null。
 * @param numECCodewords 每块纠错码字数量。
 * @return 纠错结果Pair（码字数组，纠错状态：0 无需纠错 / 1 软擦除成功）；失败返回 null。
 */
fun qcDecodeRSSoft(
    codewords: ByteArray, confidences: ByteArray?, numECCodewords: Int
): Pair<ByteArray, Int>? {
    val n = codewords.size
    if (n == 0 || n > 255 || numECCodewords <= 0 || numECCodewords >= n) return null
    val syn = ByteArray(256)
    if (!computeSyndromes(codewords, n, numECCodewords, syn)) return Pair(codewords.copyOf(), 0)

    val gamma = ByteArray(256)
    val modSyn = ByteArray(256)
    val erased = BooleanArray(n)
    gamma[0] = 1
    var gammaLen = 1
    System.arraycopy(syn, 0, modSyn, 0, numECCodewords)
    val initial = codewords.copyOf()
    if (decodeRSWithSyndromes(initial, n, numECCodewords, syn, gamma, modSyn, erased, IntArray(0), 0) == RSError.NONE) {
        return Pair(initial, 0)
    }
    val conf = confidences ?: return null
    var minConf = conf[0].toInt() and 0xFF
    var maxConf = minConf
    for (i in 1 until n) {
        val c = conf[i].toInt() and 0xFF
        minConf = minOf(minConf, c); maxConf = maxOf(maxConf, c)
    }
    if (minConf == maxConf) return null

    // 按置信度升序稳定排序索引
    val idxBuf = IntArray(n) { it }
    for (i in 1 until n) {
        val key = idxBuf[i]
        val kc = conf[key].toInt() and 0xFF
        var j = i - 1
        while (j >= 0) {
            val jc = conf[idxBuf[j]].toInt() and 0xFF
            if (jc < kc || (jc == kc && idxBuf[j] < key)) break
            idxBuf[j + 1] = idxBuf[j]
            j--
        }
        idxBuf[j + 1] = key
    }

    var maxSoftErasures = if (numECCodewords >= 12) (numECCodewords * 3) / 4 else numECCodewords / 2
    if (maxSoftErasures < 1) maxSoftErasures = 1
    if (maxSoftErasures > n - 1) maxSoftErasures = n - 1
    val erasures = IntArray(256)
    for (e in 1..maxSoftErasures) {
        val idxA = idxBuf[e - 1]
        erased[idxA] = true
        erasures[e - 1] = idxA
        val xa = QC_GF_EXP[n - 1 - idxA] and 0xFF
        gammaLen = mulLinearInPlace(gamma, gammaLen, xa, 0)
        mulLinearInPlace(modSyn, numECCodewords, xa, numECCodewords)
        val out = codewords.copyOf()
        if (decodeRSWithSyndromes(out, n, numECCodewords, syn, gamma, modSyn, erased, erasures, e) == RSError.NONE) {
            return Pair(out, 1)
        }
    }
    return null
}
