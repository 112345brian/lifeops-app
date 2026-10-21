"""Command line for the YNAB use cases: parse flags, call a use case, print the result.

`run()` takes the gateway as an argument; only `main()` (the entrypoint) builds the real one.
"""
import argparse
import sys
from pathlib import Path

from . import usecases
from .domain import YnabError, money
from .statement import parse_statement


def _parser():
    p = argparse.ArgumentParser(prog="python -m lifeops.ynab", description="YNAB from the terminal.")
    sub = p.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("list", help="show unapproved transactions")
    s.add_argument("--uncategorized", action="store_true", help="only those with no category")

    s = sub.add_parser("categorize", help="set a category on unapproved transactions (and approve)")
    s.add_argument("category")
    s.add_argument("--id", action="append", default=[], help="transaction id or 6+ char prefix")
    s.add_argument("--payee", help="every unapproved transaction with this exact payee")
    s.add_argument("--no-approve", action="store_true")
    s.add_argument("--dry-run", action="store_true")

    s = sub.add_parser("approve", help="approve transactions that already have a category")
    s.add_argument("--id", action="append", default=[])
    s.add_argument("--all", action="store_true", help="every categorized unapproved transaction")
    s.add_argument("--dry-run", action="store_true")

    s = sub.add_parser("import", help="import a bank CSV/OFX export (shows a plan unless --yes)")
    s.add_argument("file")
    s.add_argument("--account", required=True)
    s.add_argument("--yes", action="store_true")

    s = sub.add_parser("cover", help="cover overspent categories from a source (plan unless --yes)")
    s.add_argument("--from", dest="sources", action="append", default=[], metavar="CATEGORY")
    s.add_argument("--yes", action="store_true")
    return p


def _row(t):
    cat = t.category_name or "(none)"
    return f"{t.id[:8]}  {t.date}  {money(t.amount):>10}  {t.payee[:32]:<32}  {cat}"


def run(argv, gw, out=print, default_cover_sources=()):
    """Returns the process exit code. Errors the user can fix print one line and return 2."""
    args = _parser().parse_args(argv)
    try:
        if args.cmd == "list":
            txns = usecases.list_unapproved(gw, args.uncategorized)
            for t in txns:
                out(_row(t))
            out(f"{len(txns)} unapproved")
        elif args.cmd == "categorize":
            r = usecases.categorize(gw, args.category, ids=args.id, payee=args.payee,
                                    approve=not args.no_approve, dry_run=args.dry_run)
            for t in r.matched:
                out(_row(t))
            verb = "would set" if not r.applied else "set"
            out(f"{verb} {len(r.matched)} -> {r.category}" + (" and approve" if r.approved else ""))
        elif args.cmd == "approve":
            r = usecases.approve(gw, ids=args.id, all_categorized=args.all, dry_run=args.dry_run)
            for t in r.skipped_uncategorized:
                out(f"skipped (no category): {_row(t)}")
            out(f"{'approved' if r.applied else 'would approve'} {len(r.approved)}")
        elif args.cmd == "import":
            rows = parse_statement(Path(args.file).name, Path(args.file).read_text(encoding="utf-8"))
            r = usecases.import_rows(gw, rows, args.account, apply=args.yes)
            if not r.applied:
                for row in rows:
                    out(f"{row.date}  {money(row.amount):>10}  {row.payee}")
                out(f"{r.rows} rows for {r.account}; re-run with --yes to import")
            else:
                out(f"imported {r.created} new, {r.duplicates} already present ({r.account})")
        elif args.cmd == "cover":
            sources = args.sources or list(default_cover_sources)
            r = usecases.cover_overspend(gw, sources, apply=args.yes)
            for m in r.moves:
                out(f"{m.category:<32} {money(m.amount):>10}")
            if not r.moves:
                out("nothing to cover")
            elif not r.applied:
                out("plan only; re-run with --yes to apply")
    except YnabError as e:
        out(f"error: {e}")
        return 2
    return 0


def main(argv=None):
    from .. import config
    from . import adapter, rest_client
    sys.stdout.reconfigure(encoding="utf-8")
    if not config.YNAB_TOKEN:
        print("error: YNAB_TOKEN is not set (private/.env)")
        return 2
    gw = adapter.RestBudgetGateway(rest_client.YNAB())
    return run(sys.argv[1:] if argv is None else argv, gw,
               default_cover_sources=config.YNAB_COVER_ORDER)
