// On macOS, run `swift scripts/document-links.swift` after replacing the protocol PDFs.
// Only widen rows for the exact editions whose table geometry was checked.
import CryptoKit
import PDFKit

// Titles are transcribed from the Hebrew tables because PDF text extraction scrambles RTL runs.
let titles = try JSONSerialization.jsonObject(with: Data(contentsOf:
    URL(fileURLWithPath: "scripts/document-contents.json"))) as! [String: [Any]]
var documents = [String: [String: Any]]()
for name in ["bls[1].pdf", "als[1].pdf"] {
    let data = try Data(contentsOf: URL(fileURLWithPath: "public-assets/" + name))
    let pdf = PDFDocument(data: data)!
    let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    let als = hash == "8400498ba9c85f5cca38c7a8c4a4a4029f26c5db656c5280ae815e04e758c7c1"
    let bls = hash == "e4523a1372eddbd880da69329dafcab154bd7749ce81e790296b3ff61bae1b01"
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
        if (als && (2...5).contains(index)) || (bls && (2...3).contains(index)) {
            // ALS introduction has no annotation. Printed page 6 is PDF page 7.
            if als && index == 2 { links.append([6, 0, 1913, 0, 2104]) }
            let rows = Dictionary(grouping: links, by: { $0[0] }).map { target, parts in
                [target, 1420, parts.map { $0[2] }.min()!, als ? 8410 : 8590, parts.map { $0[4] }.max()!]
            }.sorted { $0[2] < $1[2] }
            // Include the cell padding, stopping at adjacent rows or section headings.
            links = rows.indices.map { i in
                var row = rows[i]
                row[2] -= i == 0 ? 40 : min(40, (row[2] - rows[i-1][4]) / 2)
                row[4] += i == rows.count-1 ? 40 : min(40, (rows[i+1][2] - row[4]) / 2)
                return row
            }
        }
        if !links.isEmpty { pages[String(index)] = links }
    }
    var document: [String: Any] = pages
    if let contents = titles[hash] {
        let destinations = (2...(als ? 5 : 3)).flatMap { pages[String($0)]!.map { $0[0] + 1 } }
        let numbers = contents.compactMap { ($0 as? [Any])?.first as? Int }
        precondition(numbers == destinations, "Contents must match the clickable PDF rows in order")
        document["contents"] = contents
    }
    documents[hash] = document
}
let output = try JSONSerialization.data(withJSONObject: documents, options: [.sortedKeys])
try output.write(to: URL(fileURLWithPath: "apps/mymada/src/main/assets/document-links.json"))
