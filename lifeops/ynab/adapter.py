"""BudgetGateway over the YNAB REST API. The only module here that knows the wire format."""
from .domain import Account, Category, CreateResult, MonthCategory, Txn, UpdateResult

_CHUNK = 100


class RestBudgetGateway:
    def __init__(self, client):
        self._c = client

    def categories(self):
        return [Category(c["id"], c["name"], g["name"])
                for g in self._c.categories() for c in g["categories"]
                if not c.get("hidden") and not c.get("deleted")]

    def accounts(self):
        return [Account(a["id"], a["name"]) for a in self._c.accounts()
                if not a.get("closed") and not a.get("deleted")]

    def unapproved(self):
        return [self._txn(t) for t in self._c.transactions(ttype="unapproved")
                if not t.get("deleted")]

    def history(self, since_date):
        return [self._txn(t) for t in self._c.transactions(since_date=since_date)
                if not t.get("deleted")]

    def update(self, updates):
        n = 0
        for i in range(0, len(updates), _CHUNK):
            body = []
            for u in updates[i:i + _CHUNK]:
                d = {"id": u.id}
                if u.category_id is not None:
                    d["category_id"] = u.category_id
                if u.approved is not None:
                    d["approved"] = u.approved
                body.append(d)
            n += len(self._c.update_transactions(body).get("transaction_ids", []))
        return UpdateResult(len(updates), n)

    def create(self, txns):
        created = dupes = 0
        for i in range(0, len(txns), _CHUNK):
            data = self._c.create_transactions([
                {"account_id": t.account_id, "date": t.date, "amount": t.amount,
                 "payee_name": t.payee, "import_id": t.import_id, "cleared": "cleared",
                 "approved": False} for t in txns[i:i + _CHUNK]])
            created += len(data.get("transaction_ids", []))
            dupes += len(data.get("duplicate_import_ids", []))
        return CreateResult(created, dupes)

    def month_categories(self):
        return [MonthCategory(c["id"], c["name"], c.get("budgeted", 0), c.get("balance", 0))
                for c in self._c.month().get("categories", [])
                if not c.get("hidden") and not c.get("deleted")]

    def assign_budget(self, category_id, milliunits):
        self._c.set_budgeted(category_id, milliunits)

    @staticmethod
    def _txn(t):
        return Txn(t["id"], t["date"], t["amount"], t.get("payee_name") or "",
                   t.get("category_id"), t.get("category_name"), bool(t.get("approved")),
                   t.get("account_name", ""), bool(t.get("transfer_account_id")))
