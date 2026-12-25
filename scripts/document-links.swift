// On macOS, run `swift scripts/document-links.swift` after replacing the protocol PDFs.
// Android versions before API 35 cannot read PDF destinations through PdfRenderer.
import CryptoKit
import PDFKit

var documents = [String: [String: [[Int]]]]()
for name in ["bls[1].pdf", "als[1].pdf"] {
    let data = try Data(contentsOf: URL(fileURLWithPath: "public-assets/" + name))
    let pdf = PDFDocument(data: data)!
    var pages = [String: [[Int]]]()
    for index in 0..<pdf.pageCount {
        let page = pdf.page(at: index)!
        let box = page.bounds(for: .cropBox)
        var links = [[Int]]()
        for annotation in page.annotations {
            guard let target = annotation.destination?.page else { continue }
            precondition(page.rotation == 0)
            let rect = annotation.bounds
            // Top-left origin, ten-thousandths of page width and height.
            let bounds = [(rect.minX - box.minX) / box.width, (box.maxY - rect.maxY) / box.height,
                          (rect.maxX - box.minX) / box.width, (box.maxY - rect.minY) / box.height]
            links.append([pdf.index(for: target)] + bounds.map { Int(($0 * 10000).rounded()) })
        }
        if !links.isEmpty { pages[String(index)] = links }
    }
    let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    documents[hash] = pages
}
let output = try JSONSerialization.data(withJSONObject: documents, options: [.sortedKeys])
try output.write(to: URL(fileURLWithPath: "apps/mymada/src/main/assets/document-links.json"))
